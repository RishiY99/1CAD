package com.cad.server;

import com.cad.engine.OsnapEngine;
import com.cad.model.AnnotationEntity;
import com.cad.model.BoundingBox;
import com.cad.model.Layer;
import com.cad.model.LineType;
import com.cad.pipeline.ProjectionPipeline;
import com.cad.sketch.OfflineJavaCvDetector;
import com.cad.sketch.SketchDetector;
import com.cad.util.JsonCodec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;

/**
 * Lightweight zero-dependency Java 21 HTTP API server powered by virtual threads.
 * Exposes all DraftCore CAD engine subsystems to the React + TypeScript frontend.
 */
public class CadServer {
    private final CadEngine engine;
    private final HttpServer server;

    public CadServer(int port) throws IOException {
        this.engine = new CadEngine();
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        registerRoutes();
    }

    private void registerRoutes() {
        server.createContext("/api/", this::dispatch);
    }

    private void dispatch(HttpExchange ex) throws IOException {
        addCors(ex);
        String method = ex.getRequestMethod().toUpperCase(Locale.US);
        if ("OPTIONS".equals(method)) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
        }

        String path = ex.getRequestURI().getPath();
        try {
            if ("GET".equals(method) && path.equals("/api/health")) {
                sendJson(ex, 200, Map.of("ok", true, "service", "draftcore-cad-java", "java", System.getProperty("java.version")));
                return;
            }
            if ("GET".equals(method) && path.equals("/api/engine/status")) {
                sendJson(ex, 200, engine.getEngineStatus());
                return;
            }

            // Dynamic Tools
            if ("GET".equals(method) && path.equals("/api/tools")) {
                sendJson(ex, 200, Map.of("tools", engine.listTools()));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/tools/config")) {
                Map<String, Object> body = readMap(ex);
                long ttl = numLong(body, "idleTimeoutSeconds", 30L);
                engine.setToolIdleTimeout(ttl);
                sendJson(ex, 200, Map.of("tools", engine.listTools(), "idleTimeoutSeconds", ttl));
                return;
            }
            if ("POST".equals(method) && path.matches("/api/tools/[^/]+/load")) {
                String id = path.split("/")[3];
                sendJson(ex, 200, Map.of("tool", engine.loadTool(id)));
                return;
            }
            if ("POST".equals(method) && path.matches("/api/tools/[^/]+/unload")) {
                String id = path.split("/")[3];
                sendJson(ex, 200, Map.of("tool", engine.unloadTool(id, "manual unload")));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/tools/line/execute")) {
                sendJson(ex, 200, engine.executeLineTool(readMap(ex)));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/tools/line/preview")) {
                sendJson(ex, 200, engine.previewLineTool(readMap(ex)));
                return;
            }

            // Viewport projection pipeline & OSNAP
            if ("POST".equals(method) && path.equals("/api/viewport/project")) {
                Map<String, Object> b = readMap(ex);
                ProjectionPipeline.ViewportRequest req = new ProjectionPipeline.ViewportRequest();
                req.width = num(b, "width", 1200);
                req.height = num(b, "height", 720);
                req.centerX = num(b, "centerX", 120);
                req.centerY = num(b, "centerY", 80);
                req.zoom = num(b, "zoom", 2.5);
                req.annotationScale = num(b, "annotationScale", 1.0);
                req.includeChunkBounds = boolObj(b.get("includeChunkBounds"), true);
                req.lodCulling = boolObj(b.get("lodCulling"), true);
                sendJson(ex, 200, engine.projectViewport(req));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/chunks/fetch")) {
                Map<String, Object> b = readMap(ex);
                double minX = num(b, "minX", -200);
                double minY = num(b, "minY", -200);
                double maxX = num(b, "maxX", 200);
                double maxY = num(b, "maxY", 200);
                BoundingBox box = new BoundingBox(Math.min(minX, maxX), Math.min(minY, maxY), Math.max(minX, maxX), Math.max(minY, maxY));
                Long clientEpoch = b.get("epoch") instanceof Number n ? n.longValue() : null;
                Map<String, Long> knownVersions = new HashMap<>();
                if (b.get("knownVersions") instanceof Map<?, ?> raw) {
                    for (Map.Entry<?, ?> entry : raw.entrySet()) {
                        if (entry.getKey() != null && entry.getValue() instanceof Number vn) {
                            knownVersions.put(String.valueOf(entry.getKey()), vn.longValue());
                        }
                    }
                }
                sendJson(ex, 200, engine.fetchChunks(box, knownVersions, clientEpoch));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/chunks/overview")) {
                Map<String, Object> b = readMap(ex);
                double minX = num(b, "minX", -5000);
                double minY = num(b, "minY", -5000);
                double maxX = num(b, "maxX", 5000);
                double maxY = num(b, "maxY", 5000);
                BoundingBox box = new BoundingBox(Math.min(minX, maxX), Math.min(minY, maxY), Math.max(minX, maxX), Math.max(minY, maxY));
                sendJson(ex, 200, engine.fetchOverview(box));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/osnap")) {
                Map<String, Object> body = readMap(ex);
                double wx = num(body, "wx", 0);
                double wy = num(body, "wy", 0);
                double aperture = num(body, "apertureWorld", 8);
                Double ax = body.get("anchorX") instanceof Number n ? n.doubleValue() : null;
                Double ay = body.get("anchorY") instanceof Number n ? n.doubleValue() : null;
                OsnapEngine.SnapModes modes = new OsnapEngine.SnapModes();
                if (body.get("modes") instanceof Map<?, ?> m) {
                    modes.enabled = boolObj(m.get("enabled"), true);
                    modes.endpoint = boolObj(m.get("endpoint"), true);
                    modes.midpoint = boolObj(m.get("midpoint"), true);
                    modes.intersection = boolObj(m.get("intersection"), true);
                    modes.perpendicular = boolObj(m.get("perpendicular"), true);
                    modes.nearest = boolObj(m.get("nearest"), true);
                    modes.point = boolObj(m.get("point"), true);
                    modes.grid = boolObj(m.get("grid"), false);
                    if (m.get("gridSize") instanceof Number gn) modes.gridSize = gn.doubleValue();
                }
                sendJson(ex, 200, engine.queryOsnap(wx, wy, aperture, ax, ay, modes));
                return;
            }

            // Selection / Entities CRUD
            if ("POST".equals(method) && path.equals("/api/select/hit")) {
                Map<String, Object> body = readMap(ex);
                String id = engine.hitTestEntity(num(body, "wx", 0), num(body, "wy", 0), num(body, "toleranceWorld", 5));
                sendJson(ex, 200, Map.of("entityId", id == null ? "" : id, "found", id != null));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/select/box")) {
                Map<String, Object> body = readMap(ex);
                List<String> ids = engine.selectBox(
                        num(body, "x1", 0), num(body, "y1", 0),
                        num(body, "x2", 0), num(body, "y2", 0),
                        boolObj(body.get("crossing"), false)
                );
                sendJson(ex, 200, Map.of("entityIds", ids));
                return;
            }
            if ("DELETE".equals(method) && path.equals("/api/entities")) {
                Map<String, Object> body = readMap(ex);
                List<String> ids = new ArrayList<>();
                if (body.get("ids") instanceof List<?> raw) {
                    for (Object o : raw) ids.add(String.valueOf(o));
                }
                sendJson(ex, 200, engine.deleteEntities(ids));
                return;
            }
            if (path.matches("/api/entities/[^/]+")) {
                String id = path.split("/")[3];
                if ("GET".equals(method)) {
                    Map<String, Object> e = engine.getEntity(id);
                    if (e == null) sendJson(ex, 404, Map.of("error", "Entity not found"));
                    else sendJson(ex, 200, e);
                    return;
                }
                if ("PUT".equals(method)) {
                    sendJson(ex, 200, engine.updateLine(id, readMap(ex)));
                    return;
                }
            }

            // Commands / Undo / Redo
            if ("POST".equals(method) && path.equals("/api/command/undo")) {
                sendJson(ex, 200, engine.undo());
                return;
            }
            if ("POST".equals(method) && path.equals("/api/command/redo")) {
                sendJson(ex, 200, engine.redo());
                return;
            }
            if ("POST".equals(method) && path.equals("/api/command/cli")) {
                Map<String, Object> body = readMap(ex);
                sendJson(ex, 200, engine.runCliCommand(str(body, "command", "")));
                return;
            }

            // Layers
            if ("GET".equals(method) && path.equals("/api/layers")) {
                sendJson(ex, 200, Map.of("layers", engine.getLayers(), "activeLayerId", engine.getActiveLayerId()));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/layers/active")) {
                Map<String, Object> body = readMap(ex);
                engine.setActiveLayerId(str(body, "layerId", "0"));
                sendJson(ex, 200, Map.of("activeLayerId", engine.getActiveLayerId()));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/layers")) {
                Layer layer = layerFromMap(readMap(ex), null);
                sendJson(ex, 200, Map.of("layer", engine.upsertLayer(layer), "layers", engine.getLayers()));
                return;
            }
            if (path.matches("/api/layers/[^/]+")) {
                String id = path.split("/")[3];
                if ("PUT".equals(method)) {
                    Layer layer = layerFromMap(readMap(ex), id);
                    sendJson(ex, 200, Map.of("layer", engine.upsertLayer(layer), "layers", engine.getLayers()));
                    return;
                }
                if ("DELETE".equals(method)) {
                    boolean ok = engine.deleteLayer(id);
                    sendJson(ex, 200, Map.of("deleted", ok, "layers", engine.getLayers(), "activeLayerId", engine.getActiveLayerId()));
                    return;
                }
            }

            // Linetypes (.lin)
            if ("GET".equals(method) && path.equals("/api/linetypes")) {
                sendJson(ex, 200, Map.of("linetypes", engine.getLineTypes()));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/linetypes/import")) {
                Map<String, Object> body = readMap(ex);
                List<LineType> imported = engine.importLin(str(body, "content", ""));
                sendJson(ex, 200, Map.of("importedCount", imported.size(), "imported", imported, "linetypes", engine.getLineTypes()));
                return;
            }

            // Point Files
            if ("POST".equals(method) && path.equals("/api/points/import")) {
                Map<String, Object> body = readMap(ex);
                sendJson(ex, 200, engine.importPoints(str(body, "content", ""), str(body, "layerId", "POINTS")));
                return;
            }

            // Annotations (scale-aware)
            if ("POST".equals(method) && path.equals("/api/annotations")) {
                Map<String, Object> b = readMap(ex);
                AnnotationEntity ann = new AnnotationEntity(
                        str(b, "id", ""),
                        str(b, "kind", "TEXT"),
                        num(b, "x1", 0), num(b, "y1", 0),
                        num(b, "x2", num(b, "x1", 0)), num(b, "y2", num(b, "y1", 0)),
                        num(b, "offset", -18),
                        b.get("text") != null ? String.valueOf(b.get("text")) : null,
                        num(b, "baseHeight", 7.0),
                        str(b, "layerId", "ANNOT")
                );
                sendJson(ex, 200, engine.addAnnotation(ann));
                return;
            }

            // DXF Import / Export
            if ("POST".equals(method) && path.equals("/api/dxf/import")) {
                Map<String, Object> body = readMap(ex);
                sendJson(ex, 200, engine.importDxf(str(body, "content", ""), boolObj(body.get("replace"), false)));
                return;
            }
            if ("GET".equals(method) && path.equals("/api/dxf/export")) {
                String dxf = engine.exportDxf();
                byte[] bytes = dxf.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/dxf; charset=utf-8");
                ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"draftcore-drawing.dxf\"");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }

            // AI Sketch-to-CAD
            if ("GET".equals(method) && path.equals("/api/sketch/sample")) {
                byte[] png = OfflineJavaCvDetector.generateSampleSketchPng();
                String b64 = Base64.getEncoder().encodeToString(png);
                sendJson(ex, 200, Map.of("imageBase64", "data:image/png;base64," + b64));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/sketch/detect")) {
                Map<String, Object> body = readMap(ex);
                String dataUrl = str(body, "imageBase64", "");
                byte[] bytes;
                if (dataUrl.isBlank()) {
                    bytes = OfflineJavaCvDetector.generateSampleSketchPng();
                    dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes);
                } else {
                    String pure = dataUrl.contains(",") ? dataUrl.substring(dataUrl.indexOf(',') + 1) : dataUrl;
                    bytes = Base64.getDecoder().decode(pure.replaceAll("\\s+", ""));
                }
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
                if (img == null) {
                    sendJson(ex, 400, Map.of("error", "Unsupported or corrupted image data."));
                    return;
                }
                SketchDetector.DetectionOptions opts = new SketchDetector.DetectionOptions();
                opts.edgeThreshold = (int) num(body, "edgeThreshold", 42);
                opts.minLineLengthPx = (int) num(body, "minLineLengthPx", 22);
                opts.orthogonalize = boolObj(body.get("orthogonalize"), true);
                opts.orthoToleranceDeg = num(body, "orthoToleranceDeg", 9.0);
                opts.snapCorners = boolObj(body.get("snapCorners"), true);
                opts.cornerSnapPx = num(body, "cornerSnapPx", 14.0);
                opts.targetWorldWidth = num(body, "targetWorldWidth", 240.0);

                String mode = str(body, "mode", "offline_cv");
                SketchDetector.DetectionResult result = engine.detectSketch(img, opts, mode);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("detection", result);
                resp.put("previewImage", dataUrl);
                sendJson(ex, 200, resp);
                return;
            }
            if ("POST".equals(method) && path.equals("/api/sketch/commit")) {
                Map<String, Object> body = readMap(ex);
                List<SketchDetector.ToolInvocation> invs = new ArrayList<>();
                if (body.get("invocations") instanceof List<?> rawList) {
                    for (Object o : rawList) {
                        if (o instanceof Map<?, ?> m) {
                            SketchDetector.ToolInvocation inv = new SketchDetector.ToolInvocation();
                            inv.tool = m.get("tool") != null ? String.valueOf(m.get("tool")) : "line";
                            inv.x1 = numObj(m.get("x1"), 0);
                            inv.y1 = numObj(m.get("y1"), 0);
                            inv.x2 = numObj(m.get("x2"), 0);
                            inv.y2 = numObj(m.get("y2"), 0);
                            inv.confidence = numObj(m.get("confidence"), 0.8);
                            inv.linetype = m.get("linetype") != null ? String.valueOf(m.get("linetype")) : "CONTINUOUS";
                            invs.add(inv);
                        }
                    }
                }
                sendJson(ex, 200, engine.commitSketchInvocations(invs, str(body, "layerId", "SKETCH")));
                return;
            }

            // Stress-Test & Drawing lifecycle
            if ("POST".equals(method) && path.equals("/api/stress-test")) {
                Map<String, Object> body = readMap(ex);
                int count = (int) num(body, "count", 10000);
                String pattern = str(body, "pattern", "grid");
                sendJson(ex, 200, engine.runStressTest(count, pattern));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/drawing/sample")) {
                engine.loadStarterBlueprint(true);
                sendJson(ex, 200, Map.of("ok", true, "extents", engine.getExtents(), "history", engine.historySnapshot()));
                return;
            }
            if ("POST".equals(method) && path.equals("/api/drawing/clear")) {
                engine.clearDrawing();
                sendJson(ex, 200, Map.of("ok", true, "history", engine.historySnapshot()));
                return;
            }
            if ("GET".equals(method) && path.equals("/api/drawing/extents")) {
                sendJson(ex, 200, Map.of("extents", engine.getExtents()));
                return;
            }

            sendJson(ex, 404, Map.of("error", "Unknown endpoint: " + method + " " + path));
        } catch (IllegalArgumentException | IllegalStateException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage() != null ? e.getMessage() : "Bad request"));
        } catch (NoSuchElementException e) {
            sendJson(ex, 404, Map.of("error", e.getMessage() != null ? e.getMessage() : "Not found"));
        } catch (Exception e) {
            e.printStackTrace();
            sendJson(ex, 500, Map.of("error", e.getMessage() != null ? e.getMessage() : "Internal server error"));
        }
    }

    public void start() {
        server.start();
    }

    public void stop() {
        engine.shutdown();
        server.stop(0);
    }

    private static Layer layerFromMap(Map<String, Object> b, String overrideId) {
        String id = overrideId != null ? overrideId : str(b, "id", "");
        String name = str(b, "name", id.isBlank() ? "LAYER" : id);
        return new Layer(
                id,
                name,
                str(b, "color", "#e2e8f0"),
                str(b, "linetype", "CONTINUOUS"),
                boolObj(b.get("visible"), true),
                boolObj(b.get("locked"), false),
                num(b, "lineweight", 1.2)
        );
    }

    private static void addCors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET,POST,PUT,DELETE,OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type,Authorization");
    }

    private static void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = JsonCodec.stringify(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Map<String, Object> readMap(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            String raw = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            return JsonCodec.parseObject(raw);
        }
    }

    private static double num(Map<String, Object> m, String k, double fallback) {
        return numObj(m.get(k), fallback);
    }

    private static double numObj(Object v, double fallback) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s); } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    private static long numLong(Map<String, Object> m, String k, long fallback) {
        return (long) num(m, k, fallback);
    }

    private static String str(Map<String, Object> m, String k, String fallback) {
        Object v = m.get(k);
        return v == null ? fallback : v.toString();
    }

    private static boolean boolObj(Object v, boolean fallback) {
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return Boolean.parseBoolean(s);
        return fallback;
    }

    public static void main(String[] args) throws IOException {
        int port = 8080;
        String envPort = System.getenv("PORT");
        if (envPort != null && !envPort.isBlank()) {
            try { port = Integer.parseInt(envPort); } catch (NumberFormatException ignored) {}
        }
        CadServer s = new CadServer(port);
        s.start();
        System.out.println("DraftCore CAD Java 21 server running on http://localhost:" + port);
        Runtime.getRuntime().addShutdownHook(new Thread(s::stop));
    }
}
