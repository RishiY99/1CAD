package com.cad.engine;

import com.cad.geometry.SpatialChunkStore;
import com.cad.model.ChunkKey;
import com.cad.model.LineEntity;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Modular dirty-region geometry computation engine.
 * Tracks modified spatial chunks and executes intersection/bounds recalculation
 * exclusively on entities inside dirty chunks — avoiding full-drawing recomputation.
 */
public class DirtyRegionEngine {
    public static final class RecomputeReport {
        public int dirtyChunksProcessed;
        public int recalculatedEntities;
        public int totalEntities;
        public int totalChunks;
        public int intersectionsFoundInDirty;
        public double recomputeMs;
        public long timestamp;

        public double savingsPercent() {
            if (totalEntities <= 0) return 0.0;
            return Math.max(0.0, 100.0 * (1.0 - (double) recalculatedEntities / totalEntities));
        }
    }

    public static final class IntersectionPoint {
        public final double x;
        public final double y;
        public final String lineA;
        public final String lineB;

        public IntersectionPoint(double x, double y, String lineA, String lineB) {
            this.x = x;
            this.y = y;
            this.lineA = lineA;
            this.lineB = lineB;
        }
    }

    private final SpatialChunkStore store;
    // Cached intersection points per chunk for O(1) chunk-local OSNAP lookup
    private final Map<ChunkKey, List<IntersectionPoint>> chunkIntersections = new ConcurrentHashMap<>();
    private final Map<ChunkKey, Double> chunkTotalLength = new ConcurrentHashMap<>();
    private volatile RecomputeReport lastReport = new RecomputeReport();
    private static final int MAX_PAIRWISE_PER_CHUNK = 180; // safety cap for dense stress-test chunks

    public DirtyRegionEngine(SpatialChunkStore store) {
        this.store = store;
    }

    /**
     * Recomputes ONLY the currently dirty chunks (draining the dirty queue).
     */
    public RecomputeReport processDirtyRegions() {
        Set<ChunkKey> dirty = store.drainDirtyChunks();
        return processChunks(dirty);
    }

    public RecomputeReport processChunks(Set<ChunkKey> targetChunks) {
        long t0 = System.nanoTime();
        RecomputeReport report = new RecomputeReport();
        report.timestamp = System.currentTimeMillis();
        report.dirtyChunksProcessed = targetChunks.size();

        Set<String> uniqueEntities = new HashSet<>();
        int totalIntersections = 0;

        for (ChunkKey ck : targetChunks) {
            Set<String> ids = store.queryLineIdsInChunks(Set.of(ck));
            if (ids.isEmpty()) {
                chunkIntersections.remove(ck);
                chunkTotalLength.remove(ck);
                continue;
            }
            List<LineEntity> localLines = new ArrayList<>(ids.size());
            double lenSum = 0.0;
            for (String id : ids) {
                LineEntity l = store.getLine(id);
                if (l != null) {
                    localLines.add(l);
                    uniqueEntities.add(id);
                    lenSum += l.length();
                }
            }
            chunkTotalLength.put(ck, lenSum);

            // Compute chunk-local intersections only inside this chunk (bounded for ultra-dense chunks)
            List<IntersectionPoint> pts = new ArrayList<>();
            int limit = Math.min(localLines.size(), MAX_PAIRWISE_PER_CHUNK);
            for (int i = 0; i < limit; i++) {
                LineEntity a = localLines.get(i);
                for (int j = i + 1; j < limit; j++) {
                    LineEntity b = localLines.get(j);
                    double[] hit = GeometryMath.segmentIntersection(
                            a.x1, a.y1, a.x2, a.y2,
                            b.x1, b.y1, b.x2, b.y2
                    );
                    if (hit != null) {
                        // Exclude exact shared endpoints so OSNAP prioritizes ENDPOINT cleanly
                        boolean sharedA = isNear(hit[0], hit[1], a.x1, a.y1) || isNear(hit[0], hit[1], a.x2, a.y2);
                        boolean sharedB = isNear(hit[0], hit[1], b.x1, b.y1) || isNear(hit[0], hit[1], b.x2, b.y2);
                        if (!(sharedA && sharedB)) {
                            pts.add(new IntersectionPoint(hit[0], hit[1], a.id, b.id));
                        }
                    }
                }
            }
            chunkIntersections.put(ck, pts);
            totalIntersections += pts.size();
        }

        SpatialChunkStore.ChunkStats stats = store.getStats();
        report.recalculatedEntities = uniqueEntities.size();
        report.totalEntities = stats.totalLines;
        report.totalChunks = stats.totalChunks;
        report.intersectionsFoundInDirty = totalIntersections;
        report.recomputeMs = (System.nanoTime() - t0) / 1_000_000.0;
        lastReport = report;
        return report;
    }

    public List<IntersectionPoint> getIntersectionsInChunks(Set<ChunkKey> keys) {
        List<IntersectionPoint> result = new ArrayList<>();
        for (ChunkKey ck : keys) {
            List<IntersectionPoint> pts = chunkIntersections.get(ck);
            if (pts != null) result.addAll(pts);
        }
        return result;
    }

    public void clearCache() {
        chunkIntersections.clear();
        chunkTotalLength.clear();
        lastReport = new RecomputeReport();
    }

    public RecomputeReport getLastReport() {
        return lastReport;
    }

    private static boolean isNear(double x1, double y1, double x2, double y2) {
        return Math.hypot(x1 - x2, y1 - y2) < 1e-4;
    }
}
