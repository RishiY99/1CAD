package com.cad.engine;

import com.cad.geometry.SpatialChunkStore;
import com.cad.model.*;

import java.util.*;

/**
 * Redesigned precision Object Snap (OSNAP) engine.
 * Architecture improvements:
 *  1. Queries ONLY the spatial chunks intersecting the cursor aperture box (O(local)).
 *  2. Uses strict semantic priority weighting so true endpoints/intersections never
 *     lose to spurious "nearest" snaps (dramatically reducing false snaps).
 *  3. Respects layer visibility so hidden layers cannot hijack snaps.
 */
public class OsnapEngine {
    public static final class SnapResult {
        public boolean snapped;
        public String type; // ENDPOINT, INTERSECTION, MIDPOINT, PERPENDICULAR, NEAREST, POINT, GRID
        public double x;
        public double y;
        public String entityId;
        public double distanceWorld;
        public int candidatesEvaluated;
        public int chunksScanned;
        public double queryMs;
    }

    public static final class SnapModes {
        public boolean enabled = true;
        public boolean endpoint = true;
        public boolean midpoint = true;
        public boolean intersection = true;
        public boolean perpendicular = true;
        public boolean nearest = true;
        public boolean point = true;
        public boolean grid = false;
        public double gridSize = 10.0;
    }

    // Lower score = higher priority when inside aperture tolerance
    private static int priorityOf(String type) {
        return switch (type) {
            case "ENDPOINT" -> 1;
            case "POINT" -> 1;
            case "INTERSECTION" -> 2;
            case "MIDPOINT" -> 3;
            case "PERPENDICULAR" -> 4;
            case "NEAREST" -> 5;
            case "GRID" -> 6;
            default -> 9;
        };
    }

    private final SpatialChunkStore store;
    private final DirtyRegionEngine dirtyEngine;

    public OsnapEngine(SpatialChunkStore store, DirtyRegionEngine dirtyEngine) {
        this.store = store;
        this.dirtyEngine = dirtyEngine;
    }

    public SnapResult snap(double cursorX, double cursorY, double apertureWorld,
                           Double anchorX, Double anchorY, SnapModes modes,
                           Map<String, Layer> layers) {
        long t0 = System.nanoTime();
        SnapResult best = new SnapResult();
        best.x = cursorX;
        best.y = cursorY;
        best.type = "NONE";

        if (modes == null || !modes.enabled) {
            best.queryMs = (System.nanoTime() - t0) / 1_000_000.0;
            return best;
        }

        double tol = Math.max(1e-3, apertureWorld);
        BoundingBox apertureBox = new BoundingBox(
                cursorX - tol, cursorY - tol,
                cursorX + tol, cursorY + tol
        );
        Set<ChunkKey> chunks = store.computeBoxChunks(apertureBox);
        best.chunksScanned = chunks.size();

        int bestPriority = Integer.MAX_VALUE;
        double bestScoreDist = Double.POSITIVE_INFINITY;
        int evaluated = 0;

        // 1. Check line candidates strictly inside aperture chunks
        Set<String> lineIds = store.queryLineIdsInChunks(chunks);
        List<LineEntity> localLines = new ArrayList<>();
        for (String id : lineIds) {
            LineEntity l = store.getLine(id);
            if (l == null) continue;
            Layer layer = layers.get(l.layerId);
            if (layer != null && !layer.visible) continue;
            evaluated++;

            // Fast bbox reject before distance tests
            if (!l.bounds().expand(tol).intersects(apertureBox)) continue;
            localLines.add(l);

            if (modes.endpoint) {
                double d1 = Math.hypot(cursorX - l.x1, cursorY - l.y1);
                if (d1 <= tol && isBetter("ENDPOINT", d1, bestPriority, bestScoreDist)) {
                    bestPriority = priorityOf("ENDPOINT");
                    bestScoreDist = d1;
                    setResult(best, "ENDPOINT", l.x1, l.y1, l.id, d1);
                }
                double d2 = Math.hypot(cursorX - l.x2, cursorY - l.y2);
                if (d2 <= tol && isBetter("ENDPOINT", d2, bestPriority, bestScoreDist)) {
                    bestPriority = priorityOf("ENDPOINT");
                    bestScoreDist = d2;
                    setResult(best, "ENDPOINT", l.x2, l.y2, l.id, d2);
                }
            }

            if (modes.midpoint) {
                double mx = l.midX(), my = l.midY();
                double dm = Math.hypot(cursorX - mx, cursorY - my);
                if (dm <= tol && isBetter("MIDPOINT", dm, bestPriority, bestScoreDist)) {
                    bestPriority = priorityOf("MIDPOINT");
                    bestScoreDist = dm;
                    setResult(best, "MIDPOINT", mx, my, l.id, dm);
                }
            }

            if (modes.perpendicular && anchorX != null && anchorY != null) {
                double[] foot = GeometryMath.perpendicularFoot(anchorX, anchorY, l.x1, l.y1, l.x2, l.y2);
                if (foot != null) {
                    double dp = Math.hypot(cursorX - foot[0], cursorY - foot[1]);
                    if (dp <= tol && isBetter("PERPENDICULAR", dp, bestPriority, bestScoreDist)) {
                        bestPriority = priorityOf("PERPENDICULAR");
                        bestScoreDist = dp;
                        setResult(best, "PERPENDICULAR", foot[0], foot[1], l.id, dp);
                    }
                }
            }

            if (modes.nearest) {
                double[] cp = GeometryMath.closestPointOnSegment(cursorX, cursorY, l.x1, l.y1, l.x2, l.y2);
                if (cp[3] <= tol * 0.75 && isBetter("NEAREST", cp[3], bestPriority, bestScoreDist)) {
                    bestPriority = priorityOf("NEAREST");
                    bestScoreDist = cp[3];
                    setResult(best, "NEAREST", cp[0], cp[1], l.id, cp[3]);
                }
            }
        }

        // 2. Check cached chunk intersections first, then exact local pair check for un-cached dense regions
        if (modes.intersection && bestPriority > priorityOf("INTERSECTION")) {
            List<DirtyRegionEngine.IntersectionPoint> cached = dirtyEngine.getIntersectionsInChunks(chunks);
            for (DirtyRegionEngine.IntersectionPoint ip : cached) {
                double di = Math.hypot(cursorX - ip.x, cursorY - ip.y);
                if (di <= tol && isBetter("INTERSECTION", di, bestPriority, bestScoreDist)) {
                    bestPriority = priorityOf("INTERSECTION");
                    bestScoreDist = di;
                    setResult(best, "INTERSECTION", ip.x, ip.y, ip.lineA, di);
                }
            }
            // Exact fallback among the tiny set of lines inside the cursor aperture
            int cap = Math.min(localLines.size(), 40);
            for (int i = 0; i < cap; i++) {
                LineEntity a = localLines.get(i);
                for (int j = i + 1; j < cap; j++) {
                    LineEntity b = localLines.get(j);
                    double[] hit = GeometryMath.segmentIntersection(a.x1, a.y1, a.x2, a.y2, b.x1, b.y1, b.x2, b.y2);
                    if (hit != null) {
                        double di = Math.hypot(cursorX - hit[0], cursorY - hit[1]);
                        if (di <= tol && isBetter("INTERSECTION", di, bestPriority, bestScoreDist)) {
                            bestPriority = priorityOf("INTERSECTION");
                            bestScoreDist = di;
                            setResult(best, "INTERSECTION", hit[0], hit[1], a.id, di);
                        }
                    }
                }
            }
        }

        // 3. Imported survey/control points
        if (modes.point) {
            Set<String> ptIds = store.queryPointIdsInChunks(chunks);
            for (String pid : ptIds) {
                PointEntity p = store.getPoint(pid);
                if (p == null) continue;
                Layer layer = layers.get(p.layerId);
                if (layer != null && !layer.visible) continue;
                evaluated++;
                double dp = Math.hypot(cursorX - p.x, cursorY - p.y);
                if (dp <= tol && isBetter("POINT", dp, bestPriority, bestScoreDist)) {
                    bestPriority = priorityOf("POINT");
                    bestScoreDist = dp;
                    setResult(best, "POINT", p.x, p.y, p.id, dp);
                }
            }
        }

        // 4. Grid snap fallback only when no higher-priority geometric snap matched
        if (modes.grid && !best.snapped && modes.gridSize > 0) {
            double gx = Math.round(cursorX / modes.gridSize) * modes.gridSize;
            double gy = Math.round(cursorY / modes.gridSize) * modes.gridSize;
            double dg = Math.hypot(cursorX - gx, cursorY - gy);
            setResult(best, "GRID", gx, gy, null, dg);
        }

        best.candidatesEvaluated = evaluated;
        best.queryMs = (System.nanoTime() - t0) / 1_000_000.0;
        return best;
    }

    private static boolean isBetter(String type, double dist, int bestPriority, double bestDist) {
        int p = priorityOf(type);
        if (p < bestPriority) return true;
        return p == bestPriority && dist < bestDist;
    }

    private static void setResult(SnapResult r, String type, double x, double y, String entityId, double dist) {
        r.snapped = true;
        r.type = type;
        r.x = x;
        r.y = y;
        r.entityId = entityId;
        r.distanceWorld = dist;
    }
}
