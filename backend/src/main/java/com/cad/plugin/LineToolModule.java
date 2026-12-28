package com.cad.plugin;

import com.cad.model.LineEntity;
import com.cad.tools.CadToolModule;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Dynamically loaded LINE tool computation module.
 * Compiled into com.cad.plugin so DynamicToolManager can load it through a
 * dedicated child-first URLClassLoader on demand and unload it after inactivity.
 */
public class LineToolModule implements CadToolModule {
    // Small reusable scratch buffer representing module working state released on unload
    private double[] scratchTrigTable;
    private boolean active;

    @Override
    public String id() {
        return "line";
    }

    @Override
    public String displayName() {
        return "Line Tool";
    }

    @Override
    public String version() {
        return "1.0.0";
    }

    @Override
    public void onLoad() {
        // Precompute a small angle lookup cache simulating tool module initialization
        this.scratchTrigTable = new double[360];
        for (int i = 0; i < 360; i++) {
            this.scratchTrigTable[i] = Math.cos(Math.toRadians(i));
        }
        this.active = true;
    }

    @Override
    public LineEntity createEntity(String id, Map<String, Object> params, String defaultLayerId) {
        if (!active) {
            throw new IllegalStateException("LineToolModule is not initialized");
        }
        double x1 = num(params, "x1", 0.0);
        double y1 = num(params, "y1", 0.0);
        double x2 = num(params, "x2", x1);
        double y2 = num(params, "y2", y1);
        boolean ortho = bool(params, "ortho", false);

        if (ortho) {
            double[] snapped = applyOrtho(x1, y1, x2, y2);
            x2 = snapped[0];
            y2 = snapped[1];
        }

        if (Math.hypot(x2 - x1, y2 - y1) < 1e-6) {
            throw new IllegalArgumentException("Line length must be greater than zero");
        }

        String layerId = str(params, "layerId", defaultLayerId != null ? defaultLayerId : "0");
        String linetype = str(params, "linetype", "BYLAYER");
        String colorOverride = str(params, "colorOverride", null);
        double lineweight = num(params, "lineweight", 0.0);
        String source = str(params, "source", "user");
        double confidence = num(params, "confidence", 1.0);

        return new LineEntity(id, x1, y1, x2, y2, layerId, linetype, colorOverride, lineweight, source, confidence);
    }

    @Override
    public Map<String, Object> computePreview(Map<String, Object> params) {
        double x1 = num(params, "x1", 0.0);
        double y1 = num(params, "y1", 0.0);
        double x2 = num(params, "x2", x1);
        double y2 = num(params, "y2", y1);
        boolean ortho = bool(params, "ortho", false);

        if (ortho) {
            double[] snapped = applyOrtho(x1, y1, x2, y2);
            x2 = snapped[0];
            y2 = snapped[1];
        }

        double dx = x2 - x1;
        double dy = y2 - y1;
        double length = Math.hypot(dx, dy);
        double angle = Math.toDegrees(Math.atan2(dy, dx));
        if (angle < 0) angle += 360.0;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("x1", x1);
        out.put("y1", y1);
        out.put("x2", x2);
        out.put("y2", y2);
        out.put("dx", dx);
        out.put("dy", dy);
        out.put("length", length);
        out.put("angleDeg", angle);
        out.put("orthoApplied", ortho);
        return out;
    }

    @Override
    public void onUnload() {
        if (scratchTrigTable != null) {
            Arrays.fill(scratchTrigTable, 0.0);
            scratchTrigTable = null;
        }
        active = false;
    }

    private static double[] applyOrtho(double x1, double y1, double x2, double y2) {
        double dx = Math.abs(x2 - x1);
        double dy = Math.abs(y2 - y1);
        if (dx >= dy) {
            return new double[]{x2, y1};
        }
        return new double[]{x1, y2};
    }

    private static double num(Map<String, Object> map, String key, double fallback) {
        if (map == null) return fallback;
        Object v = map.get(key);
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s); } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    private static boolean bool(Map<String, Object> map, String key, boolean fallback) {
        if (map == null) return fallback;
        Object v = map.get(key);
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return Boolean.parseBoolean(s);
        return fallback;
    }

    private static String str(Map<String, Object> map, String key, String fallback) {
        if (map == null) return fallback;
        Object v = map.get(key);
        if (v == null) return fallback;
        String s = v.toString().trim();
        return s.isEmpty() ? fallback : s;
    }
}
