package com.cad.server;

import com.cad.engine.*;
import com.cad.geometry.SpatialChunkStore;
import com.cad.io.DxfCodec;
import com.cad.io.LinParser;
import com.cad.io.PointFileParser;
import com.cad.model.*;
import com.cad.pipeline.ProjectionPipeline;
import com.cad.sketch.OfflineJavaCvDetector;
import com.cad.sketch.SketchDetector;
import com.cad.sketch.VisionLlmSketchDetector;
import com.cad.tools.CadToolModule;
import com.cad.tools.DynamicToolManager;
import com.cad.tools.ToolDescriptor;

import java.awt.image.BufferedImage;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central CAD application engine orchestrating all architectural pillars around
 * the single dynamically loaded LINE tool plugin:
 *  - DynamicToolManager (lazy URLClassLoader load & auto-unload)
 *  - SpatialChunkStore (partial geometry loading & LRU working set)
 *  - DirtyRegionEngine (localized chunk-only recomputation)
 *  - ProjectionPipeline (backend clipping, LOD culling, dash resolution, annotation scaling)
 *  - OsnapEngine (chunk-local priority snapping)
 *  - CommandStack (Undo/Redo)
 *  - DXF / .lin / Point-file codecs
 *  - OfflineJavaCvDetector + VisionLlmSketchDetector hook
 */
public class CadEngine {
    private final SpatialChunkStore store = new SpatialChunkStore(200.0, 192);
    private final DirtyRegionEngine dirtyEngine = new DirtyRegionEngine(store);
    private final OsnapEngine osnapEngine = new OsnapEngine(store, dirtyEngine);
    private final ProjectionPipeline projection = new ProjectionPipeline(store);
    private final DynamicToolManager toolManager = new DynamicToolManager();
    private final CommandStack commandStack = new CommandStack();
    private final OfflineJavaCvDetector offlineCv = new OfflineJavaCvDetector();
    private final VisionLlmSketchDetector visionHook = new VisionLlmSketchDetector(offlineCv);

    private final Map<String, Layer> layers = new LinkedHashMap<>();
    private final Map<String, LineType> linetypes = new LinkedHashMap<>();
    private final Map<String, Object> meta = new ConcurrentHashMap<>();
    // Bounded idempotency map so retried line commits never duplicate geometry
    private final Map<String, LineEntity> recentClientOps = Collections.synchronizedMap(
            new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, LineEntity> eldest) {
                    return size() > 512;
                }
            }
    );

    private volatile String activeLayerId = "WALLS";

    public CadEngine() {
        initDefaults();
        loadStarterBlueprint(false);
    }

    private void initDefaults() {
        linetypes.clear();
        linetypes.putAll(LinParser.defaultLineTypes());

        layers.clear();
        addLayerInternal(new Layer("0", "0", "#e2e8f0", "CONTINUOUS", true, false, 1.2));
        addLayerInternal(new Layer("WALLS", "WALLS", "#f8fafc", "CONTINUOUS", true, false, 2.0));
        addLayerInternal(new Layer("CENTER", "CENTER", "#ef4444", "CENTER", true, false, 1.0));
        addLayerInternal(new Layer("HIDDEN", "HIDDEN", "#64748b", "HIDDEN", true, false, 1.0));
        addLayerInternal(new Layer("FURNITURE", "FURNITURE", "#38bdf8", "CONTINUOUS", true, false, 1.1));
        addLayerInternal(new Layer("ANNOT", "ANNOT", "#fbbf24", "CONTINUOUS", true, false, 1.0));
        addLayerInternal(new Layer("POINTS", "POINTS", "#22c55e", "CONTINUOUS", true, false, 1.0));
        addLayerInternal(new Layer("SKETCH", "SKETCH", "#2dd4bf", "CONTINUOUS", true, false, 1.5));
        activeLayerId = "WALLS";
    }

    private void addLayerInternal(Layer l) {
        layers.put(l.id, l);
    }

    public synchronized void loadStarterBlueprint(boolean recordUndo) {
        StressTestGenerator.SampleBundle b = StressTestGenerator.createStarterBlueprint();
        if (!recordUndo) {
            store.clearAll();
            dirtyEngine.clearCache();
            commandStack.clear();
            initDefaults();
            for (LineEntity l : b.lines) store.putLine(l);
            for (PointEntity p : b.points) store.putPoint(p);
            for (AnnotationEntity a : b.annotations) store.putAnnotation(a);
            dirtyEngine.processDirtyRegions();
            return;
        }
        replaceDrawingCommand("Load Starter Blueprint", b.lines, b.points, b.annotations);
    }

    private void replaceDrawingCommand(String label, List<LineEntity> newLines,
                                       List<PointEntity> newPoints, List<AnnotationEntity> newAnn) {
        List<LineEntity> oldLines = store.getAllLines().stream().map(LineEntity::copy).toList();
        List<PointEntity> oldPoints = store.getAllPoints().stream().map(PointEntity::copy).toList();
        List<AnnotationEntity> oldAnn = store.getAllAnnotations().stream().map(AnnotationEntity::copy).toList();
        commandStack.execute(new CommandStack.CadCommand() {
            @Override public String label() { return label; }
            @Override public void execute() {
                store.clearAll();
                dirtyEngine.clearCache();
                store.putLinesBatch(newLines);
                for (PointEntity p : newPoints) store.putPoint(p);
                for (AnnotationEntity a : newAnn) store.putAnnotation(a);
                dirtyEngine.processDirtyRegions();
            }
            @Override public void undo() {
                store.clearAll();
                dirtyEngine.clearCache();
                store.putLinesBatch(oldLines);
                for (PointEntity p : oldPoints) store.putPoint(p);
                for (AnnotationEntity a : oldAnn) store.putAnnotation(a);
                dirtyEngine.processDirtyRegions();
            }
        });
    }

    // ---- Dynamic Tool Execution ----
    public synchronized Map<String, Object> executeLineTool(Map<String, Object> params) {
        String clientOpId = (params != null && params.get("clientOpId") instanceof String op && !op.isBlank())
                ? op.trim() : null;
        if (clientOpId != null) {
            LineEntity already = recentClientOps.get(clientOpId);
            if (already != null && store.getLine(already.id) != null) {
                Map<String, Object> dup = new LinkedHashMap<>();
                dup.put("entity", already);
                dup.put("tool", toolManager.getTool("line"));
                dup.put("dirtyReport", dirtyEngine.getLastReport());
                dup.put("history", historySnapshot());
                dup.put("deduplicated", true);
                return dup;
            }
        }

        CadToolModule mod = toolManager.acquire("line");
        String id = "ln-" + UUID.randomUUID().toString().substring(0, 8);
        String targetLayer = activeLayerId;
        if (params != null && params.get("layerId") instanceof String s && layers.containsKey(s)) {
            targetLayer = s;
        }
        Layer layer = layers.get(targetLayer);
        if (layer != null && layer.locked) {
            throw new IllegalStateException("Layer '" + layer.name + "' is locked.");
        }
        LineEntity created = mod.createEntity(id, params, targetLayer);

        commandStack.execute(new CommandStack.CadCommand() {
            @Override public String label() { return "LINE " + created.id; }
            @Override public void execute() {
                store.putLine(created);
                dirtyEngine.processDirtyRegions();
            }
            @Override public void undo() {
                store.removeLine(created.id);
                dirtyEngine.processDirtyRegions();
            }
        });

        if (clientOpId != null) {
            recentClientOps.put(clientOpId, created);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entity", created);
        out.put("tool", toolManager.getTool("line"));
        out.put("dirtyReport", dirtyEngine.getLastReport());
        out.put("history", historySnapshot());
        return out;
    }

    public Map<String, Object> previewLineTool(Map<String, Object> params) {
        CadToolModule mod = toolManager.acquire("line");
        Map<String, Object> preview = mod.computePreview(params);
        preview.put("tool", toolManager.getTool("line"));
        return preview;
    }

    // ---- Entities CRUD ----
    public synchronized Map<String, Object> getEntity(String id) {
        LineEntity l = store.getLine(id);
        if (l != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", "LINE");
            m.put("entity", l);
            m.put("length", l.length());
            m.put("angleDeg", l.angleDegrees());
            m.put("chunks", store.getLineChunks(id).stream().map(ChunkKey::toString).toList());
            return m;
        }
        AnnotationEntity a = store.getAnnotation(id);
        if (a != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", "ANNOTATION");
            m.put("entity", a);
            return m;
        }
        PointEntity p = store.getPoint(id);
        if (p != null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kind", "POINT");
            m.put("entity", p);
            return m;
        }
        return null;
    }

    public synchronized Map<String, Object> updateLine(String id, Map<String, Object> patch) {
        LineEntity existing = store.getLine(id);
        if (existing == null) throw new NoSuchElementException("Line not found: " + id);

        LineEntity before = existing.copy();
        LineEntity after = existing.copy();
        if (patch.get("x1") instanceof Number n) after.x1 = n.doubleValue();
        if (patch.get("y1") instanceof Number n) after.y1 = n.doubleValue();
        if (patch.get("x2") instanceof Number n) after.x2 = n.doubleValue();
        if (patch.get("y2") instanceof Number n) after.y2 = n.doubleValue();
        if (patch.get("layerId") instanceof String s && layers.containsKey(s)) after.layerId = s;
        if (patch.containsKey("linetype")) {
            Object v = patch.get("linetype");
            after.linetype = (v == null || v.toString().isBlank()) ? "BYLAYER" : v.toString().toUpperCase(Locale.US);
        }
        if (patch.containsKey("colorOverride")) {
            Object v = patch.get("colorOverride");
            after.colorOverride = (v == null || v.toString().isBlank() || "BYLAYER".equalsIgnoreCase(v.toString())) ? null : v.toString();
        }
        if (patch.get("lineweight") instanceof Number n) after.lineweight = Math.max(0.0, Math.min(8.0, n.doubleValue()));
        after.updatedAt = System.currentTimeMillis();

        commandStack.execute(new CommandStack.CadCommand() {
            @Override public String label() { return "MODIFY " + id; }
            @Override public void execute() {
                store.putLine(after);
                dirtyEngine.processDirtyRegions();
            }
            @Override public void undo() {
                store.putLine(before);
                dirtyEngine.processDirtyRegions();
            }
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entity", after);
        out.put("length", after.length());
        out.put("angleDeg", after.angleDegrees());
        out.put("dirtyReport", dirtyEngine.getLastReport());
        out.put("history", historySnapshot());
        return out;
    }

    public synchronized Map<String, Object> deleteEntities(List<String> ids) {
        List<LineEntity> removedLines = new ArrayList<>();
        List<AnnotationEntity> removedAnns = new ArrayList<>();
        List<PointEntity> removedPts = new ArrayList<>();
        for (String id : ids) {
            LineEntity l = store.getLine(id);
            if (l != null) {
                Layer layer = layers.get(l.layerId);
                if (layer != null && layer.locked) continue;
                removedLines.add(l.copy());
                continue;
            }
            AnnotationEntity a = store.getAnnotation(id);
            if (a != null) {
                removedAnns.add(a.copy());
                continue;
            }
            PointEntity p = store.getPoint(id);
            if (p != null) {
                removedPts.add(p.copy());
            }
        }
        int count = removedLines.size() + removedAnns.size() + removedPts.size();
        if (count > 0) {
            commandStack.execute(new CommandStack.CadCommand() {
                @Override public String label() { return "DELETE (" + count + ")"; }
                @Override public void execute() {
                    for (LineEntity l : removedLines) store.removeLine(l.id);
                    for (AnnotationEntity a : removedAnns) store.removeAnnotation(a.id);
                    for (PointEntity p : removedPts) store.removePoint(p.id);
                    dirtyEngine.processDirtyRegions();
                }
                @Override public void undo() {
                    for (LineEntity l : removedLines) store.putLine(l);
                    for (AnnotationEntity a : removedAnns) store.putAnnotation(a);
                    for (PointEntity p : removedPts) store.putPoint(p);
                    dirtyEngine.processDirtyRegions();
                }
            });
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deletedCount", count);
        out.put("dirtyReport", dirtyEngine.getLastReport());
        out.put("history", historySnapshot());
        return out;
    }

    public synchronized List<String> selectBox(double x1, double y1, double x2, double y2, boolean crossing) {
        BoundingBox box = BoundingBox.ofSegment(x1, y1, x2, y2);
        Set<ChunkKey> chunks = store.computeBoxChunks(box);
        Set<String> ids = store.queryLineIdsInChunks(chunks);
        List<String> matched = new ArrayList<>();
        for (String id : ids) {
            LineEntity l = store.getLine(id);
            if (l == null) continue;
            Layer layer = layers.get(l.layerId);
            if (layer != null && (!layer.visible || layer.locked)) continue;
            if (crossing) {
                if (box.contains(l.x1, l.y1) || box.contains(l.x2, l.y2)
                        || GeometryMath.segmentIntersectsBox(l.x1, l.y1, l.x2, l.y2, box)) {
                    matched.add(id);
                }
            } else {
                if (box.contains(l.x1, l.y1) && box.contains(l.x2, l.y2)) {
                    matched.add(id);
                }
            }
        }
        return matched;
    }

    public synchronized String hitTestEntity(double wx, double wy, double toleranceWorld) {
        BoundingBox box = new BoundingBox(wx - toleranceWorld, wy - toleranceWorld, wx + toleranceWorld, wy + toleranceWorld);
        Set<ChunkKey> chunks = store.computeBoxChunks(box);
        double bestDist = toleranceWorld;
        String bestId = null;

        for (String id : store.queryLineIdsInChunks(chunks)) {
            LineEntity l = store.getLine(id);
            if (l == null) continue;
            Layer layer = layers.get(l.layerId);
            if (layer != null && !layer.visible) continue;
            if (!l.bounds().expand(toleranceWorld).intersects(box)) continue;
            double d = GeometryMath.distanceToSegment(wx, wy, l.x1, l.y1, l.x2, l.y2);
            if (d < bestDist) {
                bestDist = d;
                bestId = id;
            }
        }
        return bestId;
    }

    // ---- Annotations ----
    public synchronized Map<String, Object> addAnnotation(AnnotationEntity ann) {
        if (ann.id == null || ann.id.isBlank()) {
            ann.id = "ann-" + UUID.randomUUID().toString().substring(0, 8);
        }
        if (ann.layerId == null || !layers.containsKey(ann.layerId)) {
            ann.layerId = "ANNOT";
        }
        if (ann.baseHeight <= 0) ann.baseHeight = 7.0;
        if (ann.kind == null || ann.kind.isBlank()) ann.kind = "TEXT";

        commandStack.execute(new CommandStack.CadCommand() {
            @Override public String label() { return "ANNOT " + ann.kind; }
            @Override public void execute() { store.putAnnotation(ann); }
            @Override public void undo() { store.removeAnnotation(ann.id); }
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("annotation", ann);
        out.put("history", historySnapshot());
        return out;
    }

    // ---- Viewport Projection, Chunk Fetch & OSNAP ----
    public ProjectionPipeline.ProjectionResponse projectViewport(ProjectionPipeline.ViewportRequest req) {
        return projection.project(req, layers, linetypes);
    }

    public SpatialChunkStore.ChunkFetchResult fetchChunks(BoundingBox viewport,
                                                          Map<String, Long> knownVersions,
                                                          Long clientEpoch) {
        return store.fetchChunksForViewport(viewport, knownVersions, clientEpoch);
    }

    public SpatialChunkStore.OverviewResult fetchOverview(BoundingBox viewport) {
        return store.fetchOverviewTiles(viewport, layers);
    }

    public OsnapEngine.SnapResult queryOsnap(double wx, double wy, double apertureWorld,
                                             Double anchorX, Double anchorY,
                                             OsnapEngine.SnapModes modes) {
        return osnapEngine.snap(wx, wy, apertureWorld, anchorX, anchorY, modes, layers);
    }

    // ---- Undo / Redo ----
    public synchronized Map<String, Object> undo() {
        String label = commandStack.undo();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("undone", label);
        out.put("history", historySnapshot());
        out.put("dirtyReport", dirtyEngine.getLastReport());
        return out;
    }

    public synchronized Map<String, Object> redo() {
        String label = commandStack.redo();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("redone", label);
        out.put("history", historySnapshot());
        out.put("dirtyReport", dirtyEngine.getLastReport());
        return out;
    }

    // ---- Layers ----
    public synchronized List<Layer> getLayers() {
        return new ArrayList<>(layers.values());
    }

    public synchronized String getActiveLayerId() {
        return activeLayerId;
    }

    public synchronized void setActiveLayerId(String id) {
        if (layers.containsKey(id)) this.activeLayerId = id;
    }

    public synchronized Layer upsertLayer(Layer layer) {
        if (layer.id == null || layer.id.isBlank()) {
            layer.id = layer.name.trim().toUpperCase(Locale.US).replaceAll("[^A-Z0-9_-]", "_");
        }
        if (layer.color == null || layer.color.isBlank()) layer.color = "#e2e8f0";
        if (layer.linetype == null || layer.linetype.isBlank()) layer.linetype = "CONTINUOUS";
        if (layer.lineweight <= 0) layer.lineweight = 1.2;
        layers.put(layer.id, layer);
        store.invalidateOverviewCache();
        return layer;
    }

    public synchronized boolean deleteLayer(String id) {
        if ("0".equals(id) || layers.size() <= 1) return false;
        Layer removed = layers.remove(id);
        if (removed != null && id.equals(activeLayerId)) {
            activeLayerId = layers.keySet().iterator().next();
        }
        if (removed != null) store.invalidateOverviewCache();
        return removed != null;
    }

    // ---- Linetypes (.lin) ----
    public synchronized List<LineType> getLineTypes() {
        return new ArrayList<>(linetypes.values());
    }

    public synchronized List<LineType> importLin(String content) {
        List<LineType> parsed = LinParser.parse(content);
        for (LineType lt : parsed) {
            linetypes.put(lt.name.toUpperCase(Locale.US), lt);
        }
        return parsed;
    }

    // ---- Points import ----
    public synchronized Map<String, Object> importPoints(String content, String layerId) {
        String target = (layerId != null && layers.containsKey(layerId)) ? layerId : "POINTS";
        List<PointEntity> pts = PointFileParser.parse(content, target);
        if (!pts.isEmpty()) {
            commandStack.execute(new CommandStack.CadCommand() {
                @Override public String label() { return "IMPORT POINTS (" + pts.size() + ")"; }
                @Override public void execute() {
                    for (PointEntity p : pts) store.putPoint(p);
                }
                @Override public void undo() {
                    for (PointEntity p : pts) store.removePoint(p.id);
                }
            });
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("importedCount", pts.size());
        out.put("points", pts);
        out.put("extents", store.computeExtents());
        out.put("history", historySnapshot());
        return out;
    }

    // ---- DXF Import / Export ----
    public synchronized String exportDxf() {
        return DxfCodec.exportDxf(
                layers.values(),
                linetypes.values(),
                store.getAllLines(),
                store.getAllPoints(),
                store.getAllAnnotations()
        );
    }

    public synchronized Map<String, Object> importDxf(String content, boolean replace) {
        DxfCodec.ImportResult res = DxfCodec.importDxf(content);
        for (LineType lt : res.linetypes) {
            linetypes.put(lt.name.toUpperCase(Locale.US), lt);
        }
        for (Layer l : res.layers) {
            layers.putIfAbsent(l.id, l);
        }
        // Ensure referenced layers exist
        for (LineEntity ln : res.lines) {
            layers.computeIfAbsent(ln.layerId, k -> new Layer(k, k, "#e2e8f0", "CONTINUOUS", true, false, 1.2));
        }

        if (replace) {
            replaceDrawingCommand("DXF IMPORT (" + res.lines.size() + " lines)", res.lines, res.points, res.annotations);
        } else if (!res.lines.isEmpty() || !res.points.isEmpty() || !res.annotations.isEmpty()) {
            commandStack.execute(new CommandStack.CadCommand() {
                @Override public String label() { return "DXF MERGE (" + res.lines.size() + " lines)"; }
                @Override public void execute() {
                    store.putLinesBatch(res.lines);
                    for (PointEntity p : res.points) store.putPoint(p);
                    for (AnnotationEntity a : res.annotations) store.putAnnotation(a);
                    dirtyEngine.processDirtyRegions();
                }
                @Override public void undo() {
                    for (LineEntity l : res.lines) store.removeLine(l.id);
                    for (PointEntity p : res.points) store.removePoint(p.id);
                    for (AnnotationEntity a : res.annotations) store.removeAnnotation(a.id);
                    dirtyEngine.processDirtyRegions();
                }
            });
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("linesImported", res.lines.size());
        out.put("pointsImported", res.points.size());
        out.put("annotationsImported", res.annotations.size());
        out.put("layersImported", res.layers.size());
        out.put("linetypesImported", res.linetypes.size());
        out.put("skippedEntities", res.skippedEntities);
        out.put("extents", store.computeExtents());
        out.put("history", historySnapshot());
        return out;
    }

    // ---- AI Sketch-to-CAD ----
    public SketchDetector.DetectionResult detectSketch(BufferedImage img,
                                                       SketchDetector.DetectionOptions opts,
                                                       String requestedMode) {
        if ("vision_llm".equalsIgnoreCase(requestedMode)) {
            return visionHook.detect(img, opts);
        }
        return offlineCv.detect(img, opts);
    }

    /**
     * Reconstructs detected sketch segments by genuinely invoking the dynamic LINE
     * tool module for each command (auto-loads the plugin if unloaded!).
     */
    public synchronized Map<String, Object> commitSketchInvocations(List<SketchDetector.ToolInvocation> invocations,
                                                                    String targetLayerId) {
        CadToolModule lineTool = toolManager.acquire("line");
        String layerId = (targetLayerId != null && layers.containsKey(targetLayerId)) ? targetLayerId : "SKETCH";
        List<LineEntity> created = new ArrayList<>(invocations.size());

        for (SketchDetector.ToolInvocation inv : invocations) {
            if (Math.hypot(inv.x2 - inv.x1, inv.y2 - inv.y1) < 1e-3) continue;
            Map<String, Object> params = new HashMap<>();
            params.put("x1", inv.x1);
            params.put("y1", inv.y1);
            params.put("x2", inv.x2);
            params.put("y2", inv.y2);
            params.put("layerId", layerId);
            params.put("linetype", inv.linetype != null ? inv.linetype : "CONTINUOUS");
            params.put("source", "sketch");
            params.put("confidence", inv.confidence > 0 ? inv.confidence : 0.8);
            String id = "sk-" + UUID.randomUUID().toString().substring(0, 8);
            created.add(lineTool.createEntity(id, params, layerId));
        }

        if (!created.isEmpty()) {
            commandStack.execute(new CommandStack.CadCommand() {
                @Override public String label() { return "SKETCH->CAD (" + created.size() + " lines)"; }
                @Override public void execute() {
                    store.putLinesBatch(created);
                    dirtyEngine.processDirtyRegions();
                }
                @Override public void undo() {
                    for (LineEntity l : created) store.removeLine(l.id);
                    dirtyEngine.processDirtyRegions();
                }
            });
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reconstructedCount", created.size());
        out.put("layerId", layerId);
        out.put("tool", toolManager.getTool("line"));
        out.put("dirtyReport", dirtyEngine.getLastReport());
        out.put("extents", store.computeExtents());
        out.put("history", historySnapshot());
        return out;
    }

    // ---- Stress Test & Drawing Lifecycle ----
    public synchronized Map<String, Object> runStressTest(int count, String pattern) {
        long t0 = System.nanoTime();
        List<LineEntity> generated = StressTestGenerator.generateStressLines(count, pattern);
        replaceDrawingCommand("STRESS TEST (" + generated.size() + " lines)", generated, List.of(), List.of());
        double genMs = (System.nanoTime() - t0) / 1_000_000.0;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generatedLines", generated.size());
        out.put("pattern", pattern);
        out.put("buildMs", Math.round(genMs * 100.0) / 100.0);
        out.put("chunkStats", store.getStats());
        out.put("extents", store.computeExtents());
        out.put("history", historySnapshot());
        return out;
    }

    public synchronized void clearDrawing() {
        replaceDrawingCommand("CLEAR", List.of(), List.of(), List.of());
    }

    public BoundingBox getExtents() {
        return store.computeExtents();
    }

    // ---- Tool Lifecycle Exposure ----
    public List<ToolDescriptor> listTools() {
        return toolManager.listTools();
    }

    public ToolDescriptor loadTool(String id) {
        return toolManager.loadTool(id);
    }

    public ToolDescriptor unloadTool(String id, String reason) {
        return toolManager.unloadTool(id, reason);
    }

    public void setToolIdleTimeout(long seconds) {
        toolManager.setIdleTimeoutSeconds(seconds);
    }

    // ---- Status Telemetry ----
    public Map<String, Object> getEngineStatus() {
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long totalMb = rt.totalMemory() / (1024 * 1024);
        long maxMb = rt.maxMemory() / (1024 * 1024);

        Map<String, Object> mem = new LinkedHashMap<>();
        mem.put("usedMb", usedMb);
        mem.put("totalMb", totalMb);
        mem.put("maxMb", maxMb);

        Map<String, Object> sketch = new LinkedHashMap<>();
        sketch.put("offlineCv", Map.of("name", offlineCv.name(), "available", offlineCv.isAvailable(), "detail", offlineCv.statusDetail()));
        sketch.put("visionLlm", Map.of("name", visionHook.name(), "available", visionHook.isAvailable(), "detail", visionHook.statusDetail()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runtime", "Java " + System.getProperty("java.version"));
        out.put("tools", toolManager.listTools());
        out.put("chunks", store.getStats());
        out.put("dirty", dirtyEngine.getLastReport());
        out.put("history", historySnapshot());
        out.put("memory", mem);
        out.put("activeLayerId", activeLayerId);
        out.put("sketchDetectors", sketch);
        out.put("layerCount", layers.size());
        out.put("linetypeCount", linetypes.size());
        return out;
    }

    public Map<String, Object> historySnapshot() {
        Map<String, Object> h = new LinkedHashMap<>();
        h.put("canUndo", commandStack.canUndo());
        h.put("canRedo", commandStack.canRedo());
        h.put("undoDepth", commandStack.undoDepth());
        h.put("redoDepth", commandStack.redoDepth());
        h.put("lastAction", commandStack.lastAction());
        return h;
    }

    public Map<String, Object> runCliCommand(String raw) {
        String cmd = raw == null ? "" : raw.trim();
        String upper = cmd.toUpperCase(Locale.US);
        Map<String, Object> resp = new LinkedHashMap<>();

        if (upper.equals("HELP") || upper.equals("?")) {
            resp.put("type", "INFO");
            resp.put("message", "Commands: LINE (L) | x1,y1 x2,y2 | @dx,dy | @len<deg | UNDO | REDO | ZOOM E | OSNAP | ORTHO | GRID | CHUNKS | LOAD | UNLOAD | TTL <sec> | STRESS <10000|25000|50000> | SAMPLE | CLEAR | STATUS");
        } else if (upper.equals("UNDO") || upper.equals("U")) {
            Map<String, Object> r = undo();
            resp.put("type", "REFRESH");
            resp.put("message", r.get("undone") != null ? "Undone: " + r.get("undone") : "Nothing to undo.");
        } else if (upper.equals("REDO")) {
            Map<String, Object> r = redo();
            resp.put("type", "REFRESH");
            resp.put("message", r.get("redone") != null ? "Redone: " + r.get("redone") : "Nothing to redo.");
        } else if (upper.equals("LOAD") || upper.equals("LOAD LINE")) {
            ToolDescriptor td = loadTool("line");
            resp.put("type", "STATUS");
            resp.put("message", "Loaded LINE module via " + td.classLoaderTag + " in " + String.format(Locale.US, "%.2f", td.lastLoadMs) + " ms.");
        } else if (upper.equals("UNLOAD") || upper.equals("UNLOAD LINE")) {
            ToolDescriptor td = unloadTool("line", "CLI command");
            resp.put("type", "STATUS");
            resp.put("message", "Unloaded LINE module (total unloads: " + td.unloadCount + ").");
        } else if (upper.startsWith("TTL ")) {
            try {
                long sec = Long.parseLong(upper.substring(4).trim());
                setToolIdleTimeout(sec);
                resp.put("type", "STATUS");
                resp.put("message", "Tool idle auto-unload TTL set to " + Math.max(5, sec) + "s.");
            } catch (NumberFormatException e) {
                resp.put("type", "ERROR");
                resp.put("message", "Usage: TTL <seconds>");
            }
        } else if (upper.startsWith("STRESS")) {
            String[] parts = upper.split("\\s+");
            int n = 10000;
            String pattern = "grid";
            if (parts.length >= 2) {
                try { n = Integer.parseInt(parts[1]); } catch (NumberFormatException ignored) {}
            }
            if (parts.length >= 3) pattern = parts[2].toLowerCase(Locale.US);
            Map<String, Object> r = runStressTest(n, pattern);
            resp.put("type", "EXTENTS");
            resp.put("extents", r.get("extents"));
            resp.put("message", "Generated " + r.get("generatedLines") + " lines (" + pattern + ") in " + r.get("buildMs") + " ms.");
        } else if (upper.equals("SAMPLE")) {
            loadStarterBlueprint(true);
            resp.put("type", "EXTENTS");
            resp.put("extents", getExtents());
            resp.put("message", "Loaded starter architectural blueprint.");
        } else if (upper.equals("CLEAR")) {
            clearDrawing();
            resp.put("type", "REFRESH");
            resp.put("message", "Drawing cleared (undoable).");
        } else if (upper.equals("STATUS")) {
            SpatialChunkStore.ChunkStats cs = store.getStats();
            ToolDescriptor td = toolManager.getTool("line");
            resp.put("type", "INFO");
            resp.put("message", String.format(Locale.US,
                    "Lines: %d | Chunks: %d/%d hot | Tool LINE: %s (loads=%d, unloads=%d) | Dirty: %d/%d",
                    cs.totalLines, cs.hotChunks, cs.totalChunks, td.state, td.loadCount, td.unloadCount,
                    dirtyEngine.getLastReport().recalculatedEntities, cs.totalLines));
        } else if (upper.equals("ZOOM E") || upper.equals("ZE")) {
            resp.put("type", "EXTENTS");
            resp.put("extents", getExtents());
            resp.put("message", "Zoomed to drawing extents.");
        } else {
            resp.put("type", "CLIENT_ACTION");
            resp.put("command", cmd);
            resp.put("message", "Forwarded command: " + cmd);
        }
        return resp;
    }

    public void shutdown() {
        toolManager.shutdown();
    }
}
