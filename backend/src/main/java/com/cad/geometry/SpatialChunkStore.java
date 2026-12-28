package com.cad.geometry;

import com.cad.model.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Spatial chunk store powering partial geometry loading and dirty-region updates.
 * Divides 2D world space into fixed-size tile chunks (default 200x200 world units).
 * Only chunks overlapping the active viewport are materialized into the hot LRU
 * working set, preventing full-drawing scans on large (10k-50k+ entity) models.
 */
public class SpatialChunkStore {
    public static final double DEFAULT_CHUNK_SIZE = 200.0;
    public static final int DEFAULT_MAX_HOT_CHUNKS = 192;

    public static final class ChunkStats {
        public double chunkSize;
        public int totalChunks;
        public int hotChunks;
        public int lastVisibleChunks;
        public int dirtyChunkCount;
        public long cacheHits;
        public long cacheMisses;
        public int totalLines;
        public int totalPoints;
        public int totalAnnotations;
    }

    public static final class VisibleQueryResult {
        public final Set<ChunkKey> visibleChunkKeys = new LinkedHashSet<>();
        public final Set<String> lineIds = new LinkedHashSet<>();
        public final Set<String> pointIds = new LinkedHashSet<>();
        public final Set<String> annotationIds = new LinkedHashSet<>();
        public long loadTimeNanos;
        public int cacheHits;
        public int cacheMisses;
    }

    private final double chunkSize;
    private final int maxHotChunks;

    // Master canonical entity stores (simulating persistent/cold backing store)
    private final Map<String, LineEntity> lines = new ConcurrentHashMap<>();
    private final Map<String, PointEntity> points = new ConcurrentHashMap<>();
    private final Map<String, AnnotationEntity> annotations = new ConcurrentHashMap<>();

    // Spatial partition index: chunkKey -> entity IDs belonging to that chunk
    private final Map<ChunkKey, Set<String>> lineChunks = new ConcurrentHashMap<>();
    private final Map<ChunkKey, Set<String>> pointChunks = new ConcurrentHashMap<>();
    private final Map<ChunkKey, Set<String>> annotationChunks = new ConcurrentHashMap<>();

    // Reverse index: entityId -> chunks it occupies (for fast localized removal/update)
    private final Map<String, Set<ChunkKey>> lineToChunks = new ConcurrentHashMap<>();
    private final Map<String, Set<ChunkKey>> pointToChunks = new ConcurrentHashMap<>();
    private final Map<String, Set<ChunkKey>> annotationToChunks = new ConcurrentHashMap<>();

    // Hot LRU working-set cache simulating partial chunk streaming
    private final LinkedHashMap<ChunkKey, Boolean> hotChunkCache;

    // Dirty chunks requiring localized recomputation
    private final Set<ChunkKey> dirtyChunks = ConcurrentHashMap.newKeySet();

    private final AtomicLong totalCacheHits = new AtomicLong(0);
    private final AtomicLong totalCacheMisses = new AtomicLong(0);
    private volatile int lastVisibleChunkCount = 0;

    public SpatialChunkStore() {
        this(DEFAULT_CHUNK_SIZE, DEFAULT_MAX_HOT_CHUNKS);
    }

    public SpatialChunkStore(double chunkSize, int maxHotChunks) {
        this.chunkSize = chunkSize;
        this.maxHotChunks = maxHotChunks;
        this.hotChunkCache = new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<ChunkKey, Boolean> eldest) {
                return size() > SpatialChunkStore.this.maxHotChunks;
            }
        };
    }

    public double getChunkSize() {
        return chunkSize;
    }

    public ChunkKey toChunkKey(double x, double y) {
        int cx = (int) Math.floor(x / chunkSize);
        int cy = (int) Math.floor(y / chunkSize);
        return new ChunkKey(cx, cy);
    }

    /**
     * Grid traversal (Amanatides & Woo style) to find only the exact chunks crossed
     * by a line segment rather than every chunk in its bounding box.
     */
    public Set<ChunkKey> computeLineChunks(double x1, double y1, double x2, double y2) {
        Set<ChunkKey> keys = new LinkedHashSet<>();
        int cx = (int) Math.floor(x1 / chunkSize);
        int cy = (int) Math.floor(y1 / chunkSize);
        int endCx = (int) Math.floor(x2 / chunkSize);
        int endCy = (int) Math.floor(y2 / chunkSize);
        keys.add(new ChunkKey(cx, cy));

        if (cx == endCx && cy == endCy) {
            return keys;
        }

        double dx = x2 - x1;
        double dy = y2 - y1;
        int stepX = dx > 0 ? 1 : (dx < 0 ? -1 : 0);
        int stepY = dy > 0 ? 1 : (dy < 0 ? -1 : 0);

        double tMaxX = stepX == 0 ? Double.POSITIVE_INFINITY
                : (((stepX > 0 ? (cx + 1) : cx) * chunkSize) - x1) / dx;
        double tMaxY = stepY == 0 ? Double.POSITIVE_INFINITY
                : (((stepY > 0 ? (cy + 1) : cy) * chunkSize) - y1) / dy;

        double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(chunkSize / dx);
        double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(chunkSize / dy);

        int maxSteps = Math.abs(endCx - cx) + Math.abs(endCy - cy) + 4;
        for (int i = 0; i < maxSteps && (cx != endCx || cy != endCy); i++) {
            if (tMaxX < tMaxY) {
                tMaxX += tDeltaX;
                cx += stepX;
            } else {
                tMaxY += tDeltaY;
                cy += stepY;
            }
            keys.add(new ChunkKey(cx, cy));
        }
        keys.add(new ChunkKey(endCx, endCy));
        return keys;
    }

    public Set<ChunkKey> computeBoxChunks(BoundingBox box) {
        Set<ChunkKey> keys = new LinkedHashSet<>();
        int minCx = (int) Math.floor(box.minX() / chunkSize);
        int maxCx = (int) Math.floor(box.maxX() / chunkSize);
        int minCy = (int) Math.floor(box.minY() / chunkSize);
        int maxCy = (int) Math.floor(box.maxY() / chunkSize);

        // Guard against pathological zoom-out allocating millions of empty keys
        long span = (long) (maxCx - minCx + 1) * (long) (maxCy - minCy + 1);
        if (span > 4096) {
            // Fall back to returning only existing populated chunks intersecting the box
            for (ChunkKey key : getAllPopulatedChunkKeys()) {
                if (key.cx() >= minCx && key.cx() <= maxCx && key.cy() >= minCy && key.cy() <= maxCy) {
                    keys.add(key);
                }
            }
            return keys;
        }
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cy = minCy; cy <= maxCy; cy++) {
                ChunkKey k = new ChunkKey(cx, cy);
                if (lineChunks.containsKey(k) || pointChunks.containsKey(k) || annotationChunks.containsKey(k)) {
                    keys.add(k);
                }
            }
        }
        return keys;
    }

    public synchronized Set<ChunkKey> putLine(LineEntity line) {
        Set<ChunkKey> affected = new LinkedHashSet<>();
        Set<ChunkKey> oldChunks = lineToChunks.remove(line.id);
        if (oldChunks != null) {
            for (ChunkKey ck : oldChunks) {
                removeIdFromMap(lineChunks, ck, line.id);
                affected.add(ck);
            }
        }
        lines.put(line.id, line);
        Set<ChunkKey> newChunks = computeLineChunks(line.x1, line.y1, line.x2, line.y2);
        for (ChunkKey ck : newChunks) {
            lineChunks.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(line.id);
            affected.add(ck);
        }
        lineToChunks.put(line.id, newChunks);
        dirtyChunks.addAll(affected);
        return affected;
    }

    public synchronized Set<ChunkKey> putLinesBatch(List<LineEntity> batch) {
        Set<ChunkKey> affected = new HashSet<>();
        for (LineEntity line : batch) {
            affected.addAll(putLine(line));
        }
        return affected;
    }

    public synchronized LineEntity removeLine(String id) {
        LineEntity removed = lines.remove(id);
        Set<ChunkKey> oldChunks = lineToChunks.remove(id);
        if (oldChunks != null) {
            for (ChunkKey ck : oldChunks) {
                removeIdFromMap(lineChunks, ck, id);
                dirtyChunks.add(ck);
            }
        }
        return removed;
    }

    public synchronized void putPoint(PointEntity point) {
        Set<ChunkKey> oldChunks = pointToChunks.remove(point.id);
        if (oldChunks != null) {
            for (ChunkKey ck : oldChunks) {
                removeIdFromMap(pointChunks, ck, point.id);
            }
        }
        points.put(point.id, point);
        ChunkKey ck = toChunkKey(point.x, point.y);
        pointChunks.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(point.id);
        pointToChunks.put(point.id, Set.of(ck));
        dirtyChunks.add(ck);
    }

    public synchronized void putAnnotation(AnnotationEntity ann) {
        Set<ChunkKey> oldChunks = annotationToChunks.remove(ann.id);
        if (oldChunks != null) {
            for (ChunkKey ck : oldChunks) {
                removeIdFromMap(annotationChunks, ck, ann.id);
            }
        }
        annotations.put(ann.id, ann);
        BoundingBox b = ann.bounds();
        Set<ChunkKey> keys = new LinkedHashSet<>();
        int minCx = (int) Math.floor(b.minX() / chunkSize);
        int maxCx = (int) Math.floor(b.maxX() / chunkSize);
        int minCy = (int) Math.floor(b.minY() / chunkSize);
        int maxCy = (int) Math.floor(b.maxY() / chunkSize);
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cy = minCy; cy <= maxCy; cy++) {
                ChunkKey ck = new ChunkKey(cx, cy);
                annotationChunks.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(ann.id);
                keys.add(ck);
                dirtyChunks.add(ck);
            }
        }
        annotationToChunks.put(ann.id, keys);
    }

    public synchronized AnnotationEntity removeAnnotation(String id) {
        AnnotationEntity removed = annotations.remove(id);
        Set<ChunkKey> old = annotationToChunks.remove(id);
        if (old != null) {
            for (ChunkKey ck : old) {
                removeIdFromMap(annotationChunks, ck, id);
                dirtyChunks.add(ck);
            }
        }
        return removed;
    }

    public synchronized PointEntity removePoint(String id) {
        PointEntity removed = points.remove(id);
        Set<ChunkKey> old = pointToChunks.remove(id);
        if (old != null) {
            for (ChunkKey ck : old) {
                removeIdFromMap(pointChunks, ck, id);
                dirtyChunks.add(ck);
            }
        }
        return removed;
    }

    public synchronized VisibleQueryResult queryVisibleChunks(BoundingBox viewport) {
        long t0 = System.nanoTime();
        VisibleQueryResult res = new VisibleQueryResult();
        Set<ChunkKey> keys = computeBoxChunks(viewport);
        res.visibleChunkKeys.addAll(keys);

        for (ChunkKey ck : keys) {
            if (hotChunkCache.containsKey(ck)) {
                hotChunkCache.get(ck); // bump LRU recency
                res.cacheHits++;
                totalCacheHits.incrementAndGet();
            } else {
                hotChunkCache.put(ck, Boolean.TRUE);
                res.cacheMisses++;
                totalCacheMisses.incrementAndGet();
            }
            Set<String> ls = lineChunks.get(ck);
            if (ls != null) res.lineIds.addAll(ls);
            Set<String> ps = pointChunks.get(ck);
            if (ps != null) res.pointIds.addAll(ps);
            Set<String> as = annotationChunks.get(ck);
            if (as != null) res.annotationIds.addAll(as);
        }

        lastVisibleChunkCount = keys.size();
        res.loadTimeNanos = System.nanoTime() - t0;
        return res;
    }

    /**
     * Queries only the chunks intersecting a localized region (used by OSNAP & hit-test).
     */
    public Set<String> queryLineIdsInChunks(Set<ChunkKey> keys) {
        Set<String> ids = new LinkedHashSet<>();
        for (ChunkKey ck : keys) {
            Set<String> s = lineChunks.get(ck);
            if (s != null) ids.addAll(s);
        }
        return ids;
    }

    public Set<String> queryPointIdsInChunks(Set<ChunkKey> keys) {
        Set<String> ids = new LinkedHashSet<>();
        for (ChunkKey ck : keys) {
            Set<String> s = pointChunks.get(ck);
            if (s != null) ids.addAll(s);
        }
        return ids;
    }

    public LineEntity getLine(String id) {
        return lines.get(id);
    }

    public PointEntity getPoint(String id) {
        return points.get(id);
    }

    public AnnotationEntity getAnnotation(String id) {
        return annotations.get(id);
    }

    public Collection<LineEntity> getAllLines() {
        return lines.values();
    }

    public Collection<PointEntity> getAllPoints() {
        return points.values();
    }

    public Collection<AnnotationEntity> getAllAnnotations() {
        return annotations.values();
    }

    public Set<ChunkKey> getLineChunks(String lineId) {
        Set<ChunkKey> s = lineToChunks.get(lineId);
        return s == null ? Set.of() : s;
    }

    public Set<ChunkKey> drainDirtyChunks() {
        Set<ChunkKey> snapshot = new HashSet<>(dirtyChunks);
        dirtyChunks.clear();
        return snapshot;
    }

    public Set<ChunkKey> peekDirtyChunks() {
        return new HashSet<>(dirtyChunks);
    }

    public Set<ChunkKey> getAllPopulatedChunkKeys() {
        Set<ChunkKey> keys = new HashSet<>();
        keys.addAll(lineChunks.keySet());
        keys.addAll(pointChunks.keySet());
        keys.addAll(annotationChunks.keySet());
        return keys;
    }

    public BoundingBox computeExtents() {
        if (lines.isEmpty() && points.isEmpty() && annotations.isEmpty()) {
            return new BoundingBox(-200, -150, 200, 150);
        }
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (LineEntity l : lines.values()) {
            minX = Math.min(minX, Math.min(l.x1, l.x2));
            maxX = Math.max(maxX, Math.max(l.x1, l.x2));
            minY = Math.min(minY, Math.min(l.y1, l.y2));
            maxY = Math.max(maxY, Math.max(l.y1, l.y2));
        }
        for (PointEntity p : points.values()) {
            minX = Math.min(minX, p.x);
            maxX = Math.max(maxX, p.x);
            minY = Math.min(minY, p.y);
            maxY = Math.max(maxY, p.y);
        }
        for (AnnotationEntity a : annotations.values()) {
            BoundingBox b = a.bounds();
            minX = Math.min(minX, b.minX());
            maxX = Math.max(maxX, b.maxX());
            minY = Math.min(minY, b.minY());
            maxY = Math.max(maxY, b.maxY());
        }
        double pad = Math.max(20.0, Math.max(maxX - minX, maxY - minY) * 0.08);
        return new BoundingBox(minX - pad, minY - pad, maxX + pad, maxY + pad);
    }

    public synchronized void clearAll() {
        lines.clear();
        points.clear();
        annotations.clear();
        lineChunks.clear();
        pointChunks.clear();
        annotationChunks.clear();
        lineToChunks.clear();
        pointToChunks.clear();
        annotationToChunks.clear();
        hotChunkCache.clear();
        dirtyChunks.clear();
        lastVisibleChunkCount = 0;
    }

    public synchronized ChunkStats getStats() {
        ChunkStats s = new ChunkStats();
        s.chunkSize = chunkSize;
        s.totalChunks = getAllPopulatedChunkKeys().size();
        s.hotChunks = hotChunkCache.size();
        s.lastVisibleChunks = lastVisibleChunkCount;
        s.dirtyChunkCount = dirtyChunks.size();
        s.cacheHits = totalCacheHits.get();
        s.cacheMisses = totalCacheMisses.get();
        s.totalLines = lines.size();
        s.totalPoints = points.size();
        s.totalAnnotations = annotations.size();
        return s;
    }

    public synchronized List<Map<String, Object>> getPopulatedChunkSummaries(Set<ChunkKey> hotSet) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (ChunkKey ck : getAllPopulatedChunkKeys()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("cx", ck.cx());
            m.put("cy", ck.cy());
            m.put("minX", ck.cx() * chunkSize);
            m.put("minY", ck.cy() * chunkSize);
            m.put("maxX", (ck.cx() + 1) * chunkSize);
            m.put("maxY", (ck.cy() + 1) * chunkSize);
            int lCount = lineChunks.getOrDefault(ck, Set.of()).size();
            m.put("lineCount", lCount);
            m.put("visible", hotSet != null && hotSet.contains(ck));
            list.add(m);
        }
        return list;
    }

    private static void removeIdFromMap(Map<ChunkKey, Set<String>> map, ChunkKey key, String id) {
        Set<String> set = map.get(key);
        if (set != null) {
            set.remove(id);
            if (set.isEmpty()) {
                map.remove(key);
            }
        }
    }
}
