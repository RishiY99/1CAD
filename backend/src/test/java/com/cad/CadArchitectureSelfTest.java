package com.cad;

import com.cad.engine.DirtyRegionEngine;
import com.cad.engine.OsnapEngine;
import com.cad.io.DxfCodec;
import com.cad.io.LinParser;
import com.cad.io.PointFileParser;
import com.cad.model.LineType;
import com.cad.model.PointEntity;
import com.cad.pipeline.ProjectionPipeline;
import com.cad.server.CadEngine;
import com.cad.sketch.OfflineJavaCvDetector;
import com.cad.sketch.SketchDetector;
import com.cad.tools.ToolDescriptor;
import com.cad.util.JsonCodec;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Self-contained architecture verification suite for DraftCore CAD Java 21 backend.
 */
public final class CadArchitectureSelfTest {
    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        testDynamicToolLoadUnload();
        testSpatialChunkingAndDirtyEngine();
        testOsnapPriority();
        testAnnotationProportionalScaling();
        testParsersAndDxfRoundtrip();
        testOfflineCvSketchToCad();
        testJsonCodecRoundtrip();
        System.out.println("ALL " + passed + " ARCHITECTURE TESTS PASSED.");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAILED: " + msg);
    }

    private static void testDynamicToolLoadUnload() {
        CadEngine engine = new CadEngine();
        try {
            ToolDescriptor init = engine.listTools().get(0);
            check("line".equals(init.id), "Expected line tool id");
            check("UNLOADED".equals(init.state), "Tool should start lazily UNLOADED");

            Map<String, Object> exec = engine.executeLineTool(Map.of("x1", 0, "y1", 0, "x2", 100, "y2", 0));
            ToolDescriptor loaded1 = (ToolDescriptor) exec.get("tool");
            check("LOADED".equals(loaded1.state), "Tool should be LOADED after execute");
            check(loaded1.loadCount == 1, "loadCount should be 1");
            String tag1 = loaded1.classLoaderTag;
            check(tag1 != null && tag1.startsWith("ToolCL#"), "Expected ToolCL tag");

            ToolDescriptor unloaded = engine.unloadTool("line", "test");
            check("UNLOADED".equals(unloaded.state), "Tool should be UNLOADED");
            check(unloaded.unloadCount == 1, "unloadCount should be 1");

            ToolDescriptor loaded2 = engine.loadTool("line");
            check("LOADED".equals(loaded2.state), "Tool should reload cleanly");
            check(loaded2.loadCount == 2, "loadCount should be 2");
            check(!tag1.equals(loaded2.classLoaderTag), "Reload should create fresh ClassLoader");
            System.out.println("[PASS] Dynamic URLClassLoader load/unload (" + tag1 + " -> " + loaded2.classLoaderTag + ")");
            passed++;
        } finally {
            engine.shutdown();
        }
    }

    private static void testSpatialChunkingAndDirtyEngine() {
        CadEngine engine = new CadEngine();
        try {
            Map<String, Object> stress = engine.runStressTest(10_000, "grid");
            check(((Number) stress.get("generatedLines")).intValue() == 10_000, "Expected 10,000 stress lines");

            ProjectionPipeline.ViewportRequest req = new ProjectionPipeline.ViewportRequest();
            req.width = 800; req.height = 600; req.centerX = 160; req.centerY = 128; req.zoom = 1.8;
            ProjectionPipeline.ProjectionResponse proj = engine.projectViewport(req);

            int vis = (int) proj.telemetry.get("visibleChunks");
            int total = (int) proj.telemetry.get("totalChunks");
            check(total > 20, "Expected >20 chunks, got " + total);
            check(vis < total, "Expected partial chunk load (" + vis + " < " + total + ")");

            Map<String, Object> added = engine.executeLineTool(Map.of("x1", 10, "y1", 10, "x2", 90, "y2", 50));
            DirtyRegionEngine.RecomputeReport rep = (DirtyRegionEngine.RecomputeReport) added.get("dirtyReport");
            check(rep.recalculatedEntities < 500, "Dirty recompute must stay local: " + rep.recalculatedEntities);
            check(rep.savingsPercent() > 90.0, "Expected >90% recompute savings, got " + rep.savingsPercent());
            System.out.printf("[PASS] Spatial chunking (%d/%d visible) + Dirty engine (%d/%d recalc, %.1f%% saved)%n",
                    vis, total, rep.recalculatedEntities, rep.totalEntities, rep.savingsPercent());
            passed++;
        } finally {
            engine.shutdown();
        }
    }

    private static void testOsnapPriority() {
        CadEngine engine = new CadEngine();
        try {
            engine.clearDrawing();
            engine.executeLineTool(Map.of("x1", 0, "y1", 0, "x2", 100, "y2", 0));

            OsnapEngine.SnapModes modes = new OsnapEngine.SnapModes();
            OsnapEngine.SnapResult end = engine.queryOsnap(2.0, 1.0, 10.0, null, null, modes);
            check(end.snapped && "ENDPOINT".equals(end.type), "ENDPOINT should beat NEAREST, got " + end.type);
            check(Math.abs(end.x) < 1e-6 && Math.abs(end.y) < 1e-6, "ENDPOINT coords mismatch");

            OsnapEngine.SnapResult mid = engine.queryOsnap(50.5, 1.0, 10.0, null, null, modes);
            check(mid.snapped && "MIDPOINT".equals(mid.type), "MIDPOINT should beat NEAREST, got " + mid.type);
            check(Math.abs(mid.x - 50.0) < 1e-6, "MIDPOINT coords mismatch");

            OsnapEngine.SnapResult perp = engine.queryOsnap(31.0, 1.0, 10.0, 30.0, 50.0, modes);
            check(perp.snapped && "PERPENDICULAR".equals(perp.type), "PERPENDICULAR should beat NEAREST, got " + perp.type);
            check(Math.abs(perp.x - 30.0) < 1e-6, "PERPENDICULAR x mismatch");

            System.out.println("[PASS] OSNAP priority (ENDPOINT, MIDPOINT, PERPENDICULAR over NEAREST)");
            passed++;
        } finally {
            engine.shutdown();
        }
    }

    private static void testAnnotationProportionalScaling() {
        CadEngine engine = new CadEngine();
        try {
            ProjectionPipeline.ViewportRequest req1 = new ProjectionPipeline.ViewportRequest();
            req1.centerX = 120; req1.centerY = 80; req1.zoom = 2.0; req1.annotationScale = 1.0;
            ProjectionPipeline.ProjectionResponse r1 = engine.projectViewport(req1);

            ProjectionPipeline.ViewportRequest req2 = new ProjectionPipeline.ViewportRequest();
            req2.centerX = 120; req2.centerY = 80; req2.zoom = 2.0; req2.annotationScale = 2.0;
            ProjectionPipeline.ProjectionResponse r2 = engine.projectViewport(req2);

            check(!r1.annotations.isEmpty(), "Expected starter annotations");
            double ratio = r2.annotations.get(0).fontSizePx / r1.annotations.get(0).fontSizePx;
            check(Math.abs(ratio - 2.0) < 0.05, "Expected 2x proportional annotation scale, got " + ratio);
            System.out.printf("[PASS] Proportional annotation scaling (ratio=%.2fx)%n", ratio);
            passed++;
        } finally {
            engine.shutdown();
        }
    }

    private static void testParsersAndDxfRoundtrip() {
        List<LineType> parsed = LinParser.parse("*MYDASH,Custom dash __ . __\nA,15.0,-5.0,0,-5.0\n");
        check(parsed.size() == 1 && "MYDASH".equals(parsed.get(0).name) && parsed.get(0).pattern.length == 4, ".lin parse failed");

        List<PointEntity> pts = PointFileParser.parse("ID,X,Y,Z,DESC\nP1,10.5,20.25,100.0,Corner\n15.0,30.0,101.2\n", "POINTS");
        check(pts.size() == 2, "Point file parse failed");

        CadEngine engine = new CadEngine();
        try {
            String dxf = engine.exportDxf();
            check(dxf.contains("SECTION") && dxf.contains("LINE") && dxf.contains("LTYPE"), "DXF export incomplete");
            DxfCodec.ImportResult imp = DxfCodec.importDxf(dxf);
            check(imp.lines.size() >= 15, "DXF import lines too low: " + imp.lines.size());
            check(imp.points.size() >= 3, "DXF import points too low: " + imp.points.size());
            check(imp.linetypes.size() >= 5, "DXF import linetypes too low: " + imp.linetypes.size());
            System.out.printf("[PASS] Parsers & DXF roundtrip (%d lines, %d pts, %d linetypes)%n",
                    imp.lines.size(), imp.points.size(), imp.linetypes.size());
            passed++;
        } finally {
            engine.shutdown();
        }
    }

    private static void testOfflineCvSketchToCad() throws Exception {
        byte[] png = OfflineJavaCvDetector.generateSampleSketchPng();
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
        CadEngine engine = new CadEngine();
        try {
            SketchDetector.DetectionOptions opts = new SketchDetector.DetectionOptions();
            SketchDetector.DetectionResult det = engine.detectSketch(img, opts, "offline_cv");
            check(det.invocations.size() >= 6, "Expected >=6 detected floorplan lines, got " + det.invocations.size());

            Map<String, Object> committed = engine.commitSketchInvocations(det.invocations, "SKETCH");
            check(((Number) committed.get("reconstructedCount")).intValue() == det.invocations.size(), "Reconstruct mismatch");
            check("LOADED".equals(((ToolDescriptor) committed.get("tool")).state), "LINE tool should auto-load on commit");
            System.out.printf("[PASS] Offline Java CV Sketch-to-CAD (%d invocations in %.1f ms)%n",
                    det.invocations.size(), det.processMs);
            passed++;
        } finally {
            engine.shutdown();
        }
    }

    private static void testJsonCodecRoundtrip() {
        String raw = "{\"a\":1,\"b\":\"hi\\nworld\",\"c\":[true,false,null,3.5]}";
        Map<String, Object> m = JsonCodec.parseObject(raw);
        check(((Number) m.get("a")).intValue() == 1, "JSON int mismatch");
        check("hi\nworld".equals(m.get("b")), "JSON escape mismatch");
        String out = JsonCodec.stringify(m);
        check(out.contains("\"hi\\nworld\""), "JSON stringify escape mismatch");
        System.out.println("[PASS] Zero-dependency JsonCodec roundtrip");
        passed++;
    }
}
