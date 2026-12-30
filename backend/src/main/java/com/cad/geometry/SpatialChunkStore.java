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
        public long drawingEpoch;
    }

    public static final class ChunkFetchResult {
        public long epoch;
        public double chunkSize;
        public int totalChunks;
        public int hotChunks;
        public int totalLines;
        public double loadMs;
        public int serverCacheHits;
        public int serverCacheMisses;
        public final List<String> visibleKeys = new ArrayList<>();
        public final List<String> notModifiedKeys = new ArrayList<>();
        public final List<Map<String, Object>> chunks = new ArrayList<>();
    }

    public static final class OverviewResult {
        public long epoch;
        public double chunkSize;
        public int gridResolution;
        public int totalChunks;
        public int totalLines;
        public int visibleChunks;
        public double loadMs;
        public final List<Map<String, Object>> tiles = new ArrayList<>();
    }

    private static final class CachedOverviewTile {
        final long version;
        final Map<String, Object> payload;

        CachedOverviewTile(long version, Map<String, Object> payload) {
            this.version = version;
            this.payload = payload;
        }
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

    // Monotonic version per chunk and global epoch for client IndexedDB cache validation
    private final Map<ChunkKey, Long> chunkVersions = new ConcurrentHashMap<>();
    private final Map<ChunkKey, CachedOverviewTile> overviewCache = new ConcurrentHashMap<>();
    private final AtomicLong versionSeq = new AtomicLong(1);
    private final AtomicLong drawingEpoch = new AtomicLong(1);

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
        bumpChunkVersions(affected);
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
            bumpChunkVersions(oldChunks);
        }
        return removed;
    }

    public synchronized void putPoint(PointEntity point) {
        Set<ChunkKey> affected = new LinkedHashSet<>();
        Set<ChunkKey> oldChunks = pointToChunks.remove(point.id);
        if (oldChunks != null) {
            for (ChunkKey ck : oldChunks) {
                removeIdFromMap(pointChunks, ck, point.id);
                affected.add(ck);
            }
        }
        points.put(point.id, point);
        ChunkKey ck = toChunkKey(point.x, point.y);
        pointChunks.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(point.id);
        pointToChunks.put(point.id, Set.of(ck));
        dirtyChunks.add(ck);
        affected.add(ck);
        bumpChunkVersions(affected);
    }

    public synchronized void putAnnotation(AnnotationEntity ann) {
        Set<ChunkKey> affected = new LinkedHashSet<>();
        Set<ChunkKey> oldChunks = annotationToChunks.remove(ann.id);
        if (oldChunks != null) {
            for (ChunkKey ck : oldChunks) {
                removeIdFromMap(annotationChunks, ck, ann.id);
                affected.add(ck);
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
                affected.add(ck);
            }
        }
        annotationToChunks.put(ann.id, keys);
        bumpChunkVersions(affected);
    }

    public synchronized AnnotationEntity removeAnnotation(String id) {
        AnnotationEntity removed = annotations.remove(id);
        Set<ChunkKey> old = annotationToChunks.remove(id);
        if (old != null) {
            for (ChunkKey ck : old) {
                removeIdFromMap(annotationChunks, ck, id);
                dirtyChunks.add(ck);
            }
            bumpChunkVersions(old);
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
            bumpChunkVersions(old);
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

    public synchronized ChunkFetchResult fetchChunksForViewport(BoundingBox viewport,
                                                                 Map<String, Long> knownVersions,
                                                                 Long clientEpoch) {
        long t0 = System.nanoTime();
        long currentEpoch = drawingEpoch.get();
        boolean sameEpoch = clientEpoch != null && clientEpoch == currentEpoch;

        ChunkFetchResult out = new ChunkFetchResult();
        out.epoch = currentEpoch;
        out.chunkSize = chunkSize;

        Set<ChunkKey> keys = computeBoxChunks(viewport);
        for (ChunkKey ck : keys) {
            if (hotChunkCache.containsKey(ck)) {
                hotChunkCache.get(ck);
                out.serverCacheHits++;
                totalCacheHits.incrementAndGet();
            } else {
                hotChunkCache.put(ck, Boolean.TRUE);
                out.serverCacheMisses++;
                totalCacheMisses.incrementAndGet();
            }

            String keyStr = ck.toString();
            out.visibleKeys.add(keyStr);
            long ver = chunkVersions.getOrDefault(ck, 1L);

            if (sameEpoch && knownVersions != null) {
                Long known = knownVersions.get(keyStr);
                if (known != null && known == ver) {
                    out.notModifiedKeys.add(keyStr);
                    continue;
                }
            }

            List<LineEntity> cLines = new ArrayList<>();
            Set<String> lIds = lineChunks.get(ck);
            if (lIds != null) {
                for (String id : lIds) {
                    LineEntity l = lines.get(id);
                    if (l != null) cLines.add(l);
                }
            }
            List<PointEntity> cPoints = new ArrayList<>();
            Set<String> pIds = pointChunks.get(ck);
            if (pIds != null) {
                for (String id : pIds) {
                    PointEntity p = points.get(id);
                    if (p != null) cPoints.add(p);
                }
            }
            List<AnnotationEntity> cAnns = new ArrayList<>();
            Set<String> aIds = annotationChunks.get(ck);
            if (aIds != null) {
                for (String id : aIds) {
                    AnnotationEntity a = annotations.get(id);
                    if (a != null) cAnns.add(a);
                }
            }

            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("key", keyStr);
            cm.put("cx", ck.cx());
            cm.put("cy", ck.cy());
            cm.put("version", ver);
            cm.put("minX", ck.cx() * chunkSize);
            cm.put("minY", ck.cy() * chunkSize);
            cm.put("maxX", (ck.cx() + 1) * chunkSize);
            cm.put("maxY", (ck.cy() + 1) * chunkSize);
            cm.put("lines", cLines);
            cm.put("points", cPoints);
            cm.put("annotations", cAnns);
            out.chunks.add(cm);
        }

        lastVisibleChunkCount = keys.size();
        out.totalChunks = getAllPopulatedChunkKeys().size();
        out.hotChunks = hotChunkCache.size();
        out.totalLines = lines.size();
        out.loadMs = Math.round(((System.nanoTime() - t0) / 1_000_000.0) * 100.0) / 100.0;
        return out;
    }

    public synchronized OverviewResult fetchOverviewTiles(BoundingBox viewport, Map<String, Layer> layers) {
        long t0 = System.nanoTime();
        final int GRID = 10;
        final int MAX_MAJOR_LINES = 6;
        OverviewResult out = new OverviewResult();
        out.epoch = drawingEpoch.get();
        out.chunkSize = chunkSize;
        out.gridResolution = GRID;

        Set<ChunkKey> keys = computeBoxChunks(viewport);
        for (ChunkKey ck : keys) {
            Set<String> lIds = lineChunks.get(ck);
            if (lIds == null || lIds.isEmpty()) continue;

            long ver = chunkVersions.getOrDefault(ck, 1L);
            CachedOverviewTile cached = overviewCache.get(ck);
            if (cached != null && cached.version == ver) {
                out.tiles.add(cached.payload);
                continue;
            }

            double minX = ck.cx() * chunkSize;
            double minY = ck.cy() * chunkSize;
            double cellSize = chunkSize / GRID;
            int[][] counts = new int[GRID][GRID];
            Map<String, Integer> colorFreq = new HashMap<>();
            List<LineEntity> longest = new ArrayList<>();
            int validLines = 0;

            for (String id : lIds) {
                LineEntity l = lines.get(id);
                if (l == null) continue;
                Layer layer = layers != null ? layers.get(l.layerId) : null;
                if (layer != null && !layer.visible) continue;
                validLines++;

                String col = (l.colorOverride != null && !l.colorOverride.isBlank() && !"BYLAYER".equalsIgnoreCase(l.colorOverride))
                        ? l.colorOverride
                        : (layer != null ? layer.color : "#e2e8f0");
                colorFreq.merge(col, 1, Integer::sum);

                // Sample line endpoints + midpoint into the coarse density grid
                double mx = (l.x1 + l.x2) * 0.5;
                double my = (l.y1 + l.y2) * 0.5;
                markBin(counts, minX, minY, cellSize, GRID, l.x1, l.y1);
                markBin(counts, minX, minY, cellSize, GRID, mx, my);
                markBin(counts, minX, minY, cellSize, GRID, l.x2, l.y2);

                longest.add(l);
            }

            if (validLines == 0) continue;

            String dominantColor = "#e2e8f0";
            int bestFreq = -1;
            for (Map.Entry<String, Integer> e : colorFreq.entrySet()) {
                if (e.getValue() > bestFreq) {
                    bestFreq = e.getValue();
                    dominantColor = e.getKey();
                }
            }

            List<int[]> bins = new ArrayList<>();
            for (int gx = 0; gx < GRID; gx++) {
                for (int gy = 0; gy < GRID; gy++) {
                    if (counts[gx][gy] > 0) {
                        bins.add(new int[]{gx, gy, counts[gx][gy]});
                    }
                }
            }

            longest.sort((a, b) -> Double.compare(b.length(), a.length()));
            int mLimit = Math.min(MAX_MAJOR_LINES, longest.size());
            List<double[]> majorLines = new ArrayList<>(mLimit);
            for (int i = 0; i < mLimit; i++) {
                LineEntity l = longest.get(i);
                majorLines.add(new double[]{l.x1, l.y1, l.x2, l.y2});
            }

            Map<String, Object> tile = new LinkedHashMap<>();
            tile.put("key", ck.toString());
            tile.put("version", ver);
            tile.put("minX", minX);
            tile.put("minY", minY);
            tile.put("maxX", minX + chunkSize);
            tile.put("maxY", minY + chunkSize);
            tile.put("lineCount", validLines);
            tile.put("color", dominantColor);
            tile.put("bins", bins);
            tile.put("majorLines", majorLines);

            overviewCache.put(ck, new CachedOverviewTile(ver, tile));
            out.tiles.add(tile);
        }

        out.visibleChunks = out.tiles.size();
        out.totalChunks = getAllPopulatedChunkKeys().size();
        out.totalLines = lines.size();
        out.loadMs = Math.round(((System.nanoTime() - t0) / 1_000_000.0) * 100.0) / 100.0;
        return out;
    }

    private static void markBin(int[][] counts, double minX, double minY, double cellSize, int grid, double x, double y) {
        int gx = (int) Math.floor((x - minX) / cellSize);
        int gy = (int) Math.floor((y - minY) / cellSize);
        if (gx >= 0 && gx < grid && gy >= 0 && gy < grid) {
            counts[gx][gy]++;
        }
    }

    public void invalidateOverviewCache() {
        overviewCache.clear();
    }

    public long getDrawingEpoch() {
        return drawingEpoch.get();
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
        chunkVersions.clear();
        overviewCache.clear();
        drawingEpoch.incrementAndGet();
        lastVisibleChunkCount = 0;
    }

    private void bumpChunkVersions(Collection<ChunkKey> keys) {
        if (keys == null || keys.isEmpty()) return;
        long next = versionSeq.incrementAndGet();
        for (ChunkKey ck : keys) {
            chunkVersions.put(ck, next);
            overviewCache.remove(ck);
        }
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
        s.drawingEpoch = drawingEpoch.get();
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
