package com.cad.pipeline;

import com.cad.engine.GeometryMath;
import com.cad.geometry.SpatialChunkStore;
import com.cad.model.*;

import java.util.*;

/**
 * Backend-driven geometry processing and projection pipeline.
 * Loads ONLY overlapping spatial chunks, clips line segments to the camera viewport
 * using Liang-Barsky, performs LOD sub-pixel culling when zoomed out on huge models,
 * resolves layer/.lin dash styling, scales annotations proportionally to annotationScale,
 * and emits compact projected draw primitives to the lightweight browser renderer.
 */
public class ProjectionPipeline {
    public static final class ViewportRequest {
        public double width = 1200;
        public double height = 720;
        public double centerX = 120;
        public double centerY = 80;
        public double zoom = 2.5; // pixels per world unit
        public double annotationScale = 1.0; // e.g., 1, 2, 5, 10, 20, 50, 100
        public boolean includeChunkBounds = true;
        public boolean lodCulling = true;
    }

    public static final class ProjectedLine {
        public String id;
        public double sx1, sy1, sx2, sy2;
        public String color;
        public double lineweight;
        public double[] dash;
        public String layerId;
        public boolean locked;
        public String source;
        public double confidence;
    }

    public static final class ProjectedPoint {
        public String id;
        public double sx, sy;
        public double x, y, z;
        public String label;
        public String color;
    }

    public static final class ProjectedAnnotation {
        public String id;
        public String kind;
        public double sx1, sy1, sx2, sy2;
        public double offsetPx;
        public String text;
        public double fontSizePx;
        public String color;
        public String layerId;
    }

    public static final class ProjectionResponse {
        public List<ProjectedLine> lines = new ArrayList<>();
        public List<ProjectedPoint> points = new ArrayList<>();
        public List<ProjectedAnnotation> annotations = new ArrayList<>();
        public List<Map<String, Object>> chunks = new ArrayList<>();
        public Map<String, Object> telemetry = new LinkedHashMap<>();
        public BoundingBox viewportWorld;
    }

    private final SpatialChunkStore store;

    public ProjectionPipeline(SpatialChunkStore store) {
        this.store = store;
    }

    public ProjectionResponse project(ViewportRequest req,
                                      Map<String, Layer> layers,
                                      Map<String, LineType> linetypes) {
        long t0 = System.nanoTime();
        double w = Math.max(100.0, req.width);
        double h = Math.max(100.0, req.height);
        double zoom = Math.max(0.01, Math.min(200.0, req.zoom));
        double annScale = Math.max(0.1, req.annotationScale);

        double halfW = (w * 0.5) / zoom;
        double halfH = (h * 0.5) / zoom;
        // CAD coordinate convention: +Y goes upward in world space, flipped to screen space
        BoundingBox viewWorld = new BoundingBox(
                req.centerX - halfW, req.centerY - halfH,
                req.centerX + halfW, req.centerY + halfH
        );
        // Slightly expanded clip box so dashed caps/annotations near edges don't pop harshly
        BoundingBox clipBox = viewWorld.expand(8.0 / zoom);

        SpatialChunkStore.VisibleQueryResult chunkRes = store.queryVisibleChunks(clipBox);

        ProjectionResponse resp = new ProjectionResponse();
        resp.viewportWorld = viewWorld;

        int rawCandidates = chunkRes.lineIds.size();
        int clippedOut = 0;
        int hiddenByLayer = 0;
        int subPixelCulled = 0;
        int projectedLines = 0;

        // Hard safety cap so ultra-zoomed-out 50k line views keep 60fps canvas rendering
        final int MAX_LINES_PER_FRAME = 18_000;
        int skipStride = (req.lodCulling && rawCandidates > MAX_LINES_PER_FRAME)
                ? Math.max(2, (rawCandidates / MAX_LINES_PER_FRAME))
                : 1;
        int idx = 0;

        Map<String, double[]> dashCache = new HashMap<>();

        for (String lineId : chunkRes.lineIds) {
            idx++;
            if (skipStride > 1 && (idx % skipStride != 0)) {
                subPixelCulled++;
                continue;
            }
            LineEntity line = store.getLine(lineId);
            if (line == null) continue;

            Layer layer = layers.get(line.layerId);
            if (layer != null && !layer.visible) {
                hiddenByLayer++;
                continue;
            }

            // LOD sub-pixel culling when zoomed far out
            if (req.lodCulling) {
                double screenLen = Math.hypot((line.x2 - line.x1) * zoom, (line.y2 - line.y1) * zoom);
                if (screenLen < 0.75) {
                    subPixelCulled++;
                    continue;
                }
            }

            double[] clipped = GeometryMath.clipSegment(line.x1, line.y1, line.x2, line.y2, clipBox);
            if (clipped == null) {
                clippedOut++;
                continue;
            }

            ProjectedLine pl = new ProjectedLine();
            pl.id = line.id;
            pl.sx1 = worldToScreenX(clipped[0], req.centerX, w, zoom);
            pl.sy1 = worldToScreenY(clipped[1], req.centerY, h, zoom);
            pl.sx2 = worldToScreenX(clipped[2], req.centerX, w, zoom);
            pl.sy2 = worldToScreenY(clipped[3], req.centerY, h, zoom);

            String color = (line.colorOverride != null && !line.colorOverride.isBlank() && !"BYLAYER".equalsIgnoreCase(line.colorOverride))
                    ? line.colorOverride
                    : (layer != null ? layer.color : "#e2e8f0");
            String ltName = (line.linetype != null && !line.linetype.isBlank() && !"BYLAYER".equalsIgnoreCase(line.linetype))
                    ? line.linetype.toUpperCase()
                    : (layer != null && layer.linetype != null ? layer.linetype.toUpperCase() : "CONTINUOUS");

            pl.color = color;
            pl.lineweight = line.lineweight > 0 ? line.lineweight : (layer != null ? layer.lineweight : 1.2);
            pl.layerId = line.layerId;
            pl.locked = layer != null && layer.locked;
            pl.source = line.source;
            pl.confidence = line.confidence;

            double[] dash = dashCache.computeIfAbsent(ltName, name -> {
                LineType lt = linetypes.get(name);
                return lt == null ? new double[0] : lt.toCanvasDash(Math.max(0.7, Math.min(2.2, zoom * 0.45)));
            });
            pl.dash = dash;

            resp.lines.add(pl);
            projectedLines++;
        }

        // Points
        for (String pid : chunkRes.pointIds) {
            PointEntity p = store.getPoint(pid);
            if (p == null) continue;
            Layer layer = layers.get(p.layerId);
            if (layer != null && !layer.visible) continue;
            if (!clipBox.contains(p.x, p.y)) continue;

            ProjectedPoint pp = new ProjectedPoint();
            pp.id = p.id;
            pp.x = p.x;
            pp.y = p.y;
            pp.z = p.z;
            pp.sx = worldToScreenX(p.x, req.centerX, w, zoom);
            pp.sy = worldToScreenY(p.y, req.centerY, h, zoom);
            pp.label = p.label;
            pp.color = layer != null ? layer.color : "#f59e0b";
            resp.points.add(pp);
        }

        // Scale-aware Annotations (text & dimensions scale proportionally with annotationScale!)
        for (String aid : chunkRes.annotationIds) {
            AnnotationEntity a = store.getAnnotation(aid);
            if (a == null) continue;
            Layer layer = layers.get(a.layerId);
            if (layer != null && !layer.visible) continue;

            ProjectedAnnotation pa = new ProjectedAnnotation();
            pa.id = a.id;
            pa.kind = a.kind;
            pa.sx1 = worldToScreenX(a.x1, req.centerX, w, zoom);
            pa.sy1 = worldToScreenY(a.y1, req.centerY, h, zoom);
            pa.sx2 = worldToScreenX(a.x2, req.centerX, w, zoom);
            pa.sy2 = worldToScreenY(a.y2, req.centerY, h, zoom);
            pa.offsetPx = a.offset * zoom;
            pa.color = layer != null ? layer.color : "#38bdf8";
            pa.layerId = a.layerId;

            if ("DIMENSION".equalsIgnoreCase(a.kind) && (a.text == null || a.text.isBlank())) {
                double dist = Math.hypot(a.x2 - a.x1, a.y2 - a.y1);
                pa.text = String.format(Locale.US, "%.2f", dist);
            } else {
                pa.text = a.text != null ? a.text : "";
            }
            // Key requirement: annotation scales proportionally to the user-selected annotation scale
            double effectiveWorldHeight = a.baseHeight * annScale;
            pa.fontSizePx = Math.max(8.0, Math.min(72.0, effectiveWorldHeight * zoom));
            resp.annotations.add(pa);
        }

        if (req.includeChunkBounds) {
            double cs = store.getChunkSize();
            for (ChunkKey ck : chunkRes.visibleChunkKeys) {
                double minX = ck.cx() * cs;
                double minY = ck.cy() * cs;
                double maxX = minX + cs;
                double maxY = minY + cs;
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("key", ck.toString());
                cm.put("sx", worldToScreenX(minX, req.centerX, w, zoom));
                cm.put("sy", worldToScreenY(maxY, req.centerY, h, zoom));
                cm.put("w", cs * zoom);
                cm.put("h", cs * zoom);
                cm.put("visible", true);
                resp.chunks.add(cm);
            }
        }

        double totalMs = (System.nanoTime() - t0) / 1_000_000.0;
        SpatialChunkStore.ChunkStats cs = store.getStats();
        resp.telemetry.put("projectionMs", round2(totalMs));
        resp.telemetry.put("chunkLoadMs", round2(chunkRes.loadTimeNanos / 1_000_000.0));
        resp.telemetry.put("visibleChunks", chunkRes.visibleChunkKeys.size());
        resp.telemetry.put("hotChunks", cs.hotChunks);
        resp.telemetry.put("totalChunks", cs.totalChunks);
        resp.telemetry.put("rawInChunks", rawCandidates);
        resp.telemetry.put("projectedLines", projectedLines);
        resp.telemetry.put("clippedOut", clippedOut);
        resp.telemetry.put("subPixelCulled", subPixelCulled);
        resp.telemetry.put("hiddenByLayer", hiddenByLayer);
        resp.telemetry.put("totalLines", cs.totalLines);
        resp.telemetry.put("cacheHits", chunkRes.cacheHits);
        resp.telemetry.put("cacheMisses", chunkRes.cacheMisses);
        resp.telemetry.put("lodStride", skipStride);
        return resp;
    }

    public static double worldToScreenX(double wx, double centerX, double width, double zoom) {
        return width * 0.5 + (wx - centerX) * zoom;
    }

    public static double worldToScreenY(double wy, double centerY, double height, double zoom) {
        return height * 0.5 - (wy - centerY) * zoom;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
