package com.cad.io;

import com.cad.model.*;

import java.util.*;

/**
 * Cross-vendor DXF (ASCII R12/R2000 compatible) importer & exporter.
 * Preserves LINE entities, POINT entities, TEXT annotations, LWPOLYLINE (exploded
 * to LINE segments for our single-tool architecture), LAYER definitions, custom LTYPE
 * dash tables, and ACI color mapping.
 */
public final class DxfCodec {
    private DxfCodec() {}

    public static final class ImportResult {
        public final List<Layer> layers = new ArrayList<>();
        public final List<LineType> linetypes = new ArrayList<>();
        public final List<LineEntity> lines = new ArrayList<>();
        public final List<PointEntity> points = new ArrayList<>();
        public final List<AnnotationEntity> annotations = new ArrayList<>();
        public int skippedEntities = 0;
    }

    // Standard AutoCAD Color Index (ACI) subset -> hex
    private static final Map<Integer, String> ACI_TO_HEX = Map.ofEntries(
            Map.entry(1, "#ef4444"),
            Map.entry(2, "#facc15"),
            Map.entry(3, "#22c55e"),
            Map.entry(4, "#38bdf8"),
            Map.entry(5, "#3b82f6"),
            Map.entry(6, "#ec4899"),
            Map.entry(7, "#e2e8f0"),
            Map.entry(8, "#94a3b8"),
            Map.entry(9, "#cbd5e1"),
            Map.entry(30, "#fb923c"),
            Map.entry(40, "#fbbf24"),
            Map.entry(140, "#0ea5e9")
    );

    public static String exportDxf(Collection<Layer> layers,
                                   Collection<LineType> linetypes,
                                   Collection<LineEntity> lines,
                                   Collection<PointEntity> points,
                                   Collection<AnnotationEntity> annotations) {
        StringBuilder sb = new StringBuilder(Math.max(4096, lines.size() * 140));
        // HEADER
        pair(sb, 0, "SECTION");
        pair(sb, 2, "HEADER");
        pair(sb, 9, "$ACADVER");
        pair(sb, 1, "AC1015");
        pair(sb, 9, "$INSUNITS");
        pair(sb, 70, "4"); // millimeters
        pair(sb, 0, "ENDSEC");

        // TABLES
        pair(sb, 0, "SECTION");
        pair(sb, 2, "TABLES");

        // LTYPE Table
        pair(sb, 0, "TABLE");
        pair(sb, 2, "LTYPE");
        pair(sb, 70, String.valueOf(linetypes.size()));
        for (LineType lt : linetypes) {
            pair(sb, 0, "LTYPE");
            pair(sb, 2, lt.name.toUpperCase(Locale.US));
            pair(sb, 70, "0");
            pair(sb, 3, lt.description != null ? lt.description : lt.name);
            pair(sb, 72, "65"); // 'A' alignment code
            double[] p = lt.pattern != null ? lt.pattern : new double[0];
            pair(sb, 73, String.valueOf(p.length));
            double total = 0.0;
            for (double v : p) total += Math.abs(v);
            pair(sb, 40, fmt(total));
            for (double v : p) pair(sb, 49, fmt(v));
        }
        pair(sb, 0, "ENDTAB");

        // LAYER Table
        pair(sb, 0, "TABLE");
        pair(sb, 2, "LAYER");
        pair(sb, 70, String.valueOf(layers.size()));
        for (Layer layer : layers) {
            pair(sb, 0, "LAYER");
            pair(sb, 2, layer.name);
            pair(sb, 70, layer.locked ? "4" : "0");
            int aci = hexToAci(layer.color);
            pair(sb, 62, String.valueOf(layer.visible ? aci : -aci));
            pair(sb, 6, (layer.linetype != null && !layer.linetype.isBlank()) ? layer.linetype.toUpperCase(Locale.US) : "CONTINUOUS");
        }
        pair(sb, 0, "ENDTAB");
        pair(sb, 0, "ENDSEC");

        // ENTITIES
        pair(sb, 0, "SECTION");
        pair(sb, 2, "ENTITIES");

        Map<String, String> layerNames = new HashMap<>();
        for (Layer l : layers) layerNames.put(l.id, l.name);

        for (LineEntity l : lines) {
            pair(sb, 0, "LINE");
            pair(sb, 8, layerNames.getOrDefault(l.layerId, "0"));
            if (l.linetype != null && !l.linetype.isBlank() && !"BYLAYER".equalsIgnoreCase(l.linetype)) {
                pair(sb, 6, l.linetype.toUpperCase(Locale.US));
            }
            if (l.colorOverride != null && !l.colorOverride.isBlank() && !"BYLAYER".equalsIgnoreCase(l.colorOverride)) {
                pair(sb, 62, String.valueOf(hexToAci(l.colorOverride)));
            }
            pair(sb, 10, fmt(l.x1));
            pair(sb, 20, fmt(l.y1));
            pair(sb, 30, "0.0");
            pair(sb, 11, fmt(l.x2));
            pair(sb, 21, fmt(l.y2));
            pair(sb, 31, "0.0");
        }

        for (PointEntity p : points) {
            pair(sb, 0, "POINT");
            pair(sb, 8, layerNames.getOrDefault(p.layerId, "POINTS"));
            pair(sb, 10, fmt(p.x));
            pair(sb, 20, fmt(p.y));
            pair(sb, 30, fmt(p.z));
        }

        for (AnnotationEntity a : annotations) {
            String layerName = layerNames.getOrDefault(a.layerId, "ANNOT");
            if ("DIMENSION".equalsIgnoreCase(a.kind)) {
                // Export dimension baseline as a readable LINE + TEXT label for universal viewer support
                double dx = a.x2 - a.x1, dy = a.y2 - a.y1;
                double len = Math.hypot(dx, dy);
                if (len > 1e-6) {
                    double nx = -dy / len, ny = dx / len;
                    double ox1 = a.x1 + nx * a.offset, oy1 = a.y1 + ny * a.offset;
                    double ox2 = a.x2 + nx * a.offset, oy2 = a.y2 + ny * a.offset;
                    pair(sb, 0, "LINE");
                    pair(sb, 8, layerName);
                    pair(sb, 10, fmt(ox1)); pair(sb, 20, fmt(oy1)); pair(sb, 30, "0.0");
                    pair(sb, 11, fmt(ox2)); pair(sb, 21, fmt(oy2)); pair(sb, 31, "0.0");

                    pair(sb, 0, "TEXT");
                    pair(sb, 8, layerName);
                    pair(sb, 10, fmt((ox1 + ox2) * 0.5));
                    pair(sb, 20, fmt((oy1 + oy2) * 0.5));
                    pair(sb, 30, "0.0");
                    pair(sb, 40, fmt(Math.max(1.0, a.baseHeight)));
                    pair(sb, 1, (a.text != null && !a.text.isBlank()) ? a.text : String.format(Locale.US, "%.2f", len));
                }
            } else {
                pair(sb, 0, "TEXT");
                pair(sb, 8, layerName);
                pair(sb, 10, fmt(a.x1));
                pair(sb, 20, fmt(a.y1));
                pair(sb, 30, "0.0");
                pair(sb, 40, fmt(Math.max(1.0, a.baseHeight)));
                pair(sb, 1, a.text != null ? a.text : "");
            }
        }

        pair(sb, 0, "ENDSEC");
        pair(sb, 0, "EOF");
        return sb.toString();
    }

    public static ImportResult importDxf(String content) {
        ImportResult out = new ImportResult();
        if (content == null || content.isBlank()) return out;

        String[] rawLines = content.split("\\r?\\n");
        List<int[]> codes = new ArrayList<>();
        List<String> vals = new ArrayList<>();
        for (int i = 0; i + 1 < rawLines.length; i += 2) {
            try {
                int code = Integer.parseInt(rawLines[i].trim());
                codes.add(new int[]{code});
                vals.add(rawLines[i + 1].trim());
            } catch (NumberFormatException ignored) {}
        }

        String section = "";
        int i = 0;
        while (i < codes.size()) {
            int code = codes.get(i)[0];
            String val = vals.get(i);
            if (code == 0 && "SECTION".equalsIgnoreCase(val) && i + 1 < codes.size() && codes.get(i + 1)[0] == 2) {
                section = vals.get(i + 1).toUpperCase(Locale.US);
                i += 2;
                continue;
            }
            if (code == 0 && "ENDSEC".equalsIgnoreCase(val)) {
                section = "";
                i++;
                continue;
            }
            if (code == 0 && "EOF".equalsIgnoreCase(val)) {
                break;
            }

            if ("TABLES".equals(section) && code == 0 && "LAYER".equalsIgnoreCase(val)) {
                i = parseLayer(codes, vals, i + 1, out);
                continue;
            }
            if ("TABLES".equals(section) && code == 0 && "LTYPE".equalsIgnoreCase(val)) {
                i = parseLtype(codes, vals, i + 1, out);
                continue;
            }
            if ("ENTITIES".equals(section) && code == 0) {
                String etype = val.toUpperCase(Locale.US);
                i = switch (etype) {
                    case "LINE" -> parseLine(codes, vals, i + 1, out);
                    case "POINT" -> parsePoint(codes, vals, i + 1, out);
                    case "TEXT", "MTEXT" -> parseText(codes, vals, i + 1, out);
                    case "LWPOLYLINE" -> parseLwPolyline(codes, vals, i + 1, out);
                    default -> {
                        out.skippedEntities++;
                        yield skipEntity(codes, i + 1);
                    }
                };
                continue;
            }
            i++;
        }
        return out;
    }

    private static int parseLayer(List<int[]> codes, List<String> vals, int i, ImportResult out) {
        String name = null, lt = "CONTINUOUS", color = "#e2e8f0";
        boolean visible = true, locked = false;
        while (i < codes.size() && codes.get(i)[0] != 0) {
            int c = codes.get(i)[0];
            String v = vals.get(i);
            switch (c) {
                case 2 -> name = v;
                case 6 -> lt = v.toUpperCase(Locale.US);
                case 62 -> {
                    try {
                        int aci = Integer.parseInt(v);
                        visible = aci >= 0;
                        color = ACI_TO_HEX.getOrDefault(Math.abs(aci), "#e2e8f0");
                    } catch (NumberFormatException ignored) {}
                }
                case 70 -> {
                    try { locked = (Integer.parseInt(v) & 4) != 0; } catch (NumberFormatException ignored) {}
                }
            }
            i++;
        }
        if (name != null && !name.isBlank()) {
            out.layers.add(new Layer(name.toUpperCase(Locale.US), name, color, lt, visible, locked, 1.3));
        }
        return i;
    }

    private static int parseLtype(List<int[]> codes, List<String> vals, int i, ImportResult out) {
        String name = null, desc = "";
        List<Double> pat = new ArrayList<>();
        while (i < codes.size() && codes.get(i)[0] != 0) {
            int c = codes.get(i)[0];
            String v = vals.get(i);
            switch (c) {
                case 2 -> name = v.toUpperCase(Locale.US);
                case 3 -> desc = v;
                case 49 -> {
                    try { pat.add(Double.parseDouble(v)); } catch (NumberFormatException ignored) {}
                }
            }
            i++;
        }
        if (name != null && !name.isBlank() && !"BYLAYER".equals(name) && !"BYBLOCK".equals(name)) {
            double[] arr = new double[pat.size()];
            for (int k = 0; k < pat.size(); k++) arr[k] = pat.get(k);
            out.linetypes.add(new LineType(name, desc, arr, true));
        }
        return i;
    }

    private static int parseLine(List<int[]> codes, List<String> vals, int i, ImportResult out) {
        double x1 = 0, y1 = 0, x2 = 0, y2 = 0;
        String layer = "0", lt = "BYLAYER", color = null;
        while (i < codes.size() && codes.get(i)[0] != 0) {
            int c = codes.get(i)[0];
            String v = vals.get(i);
            switch (c) {
                case 8 -> layer = v.toUpperCase(Locale.US);
                case 6 -> lt = v.toUpperCase(Locale.US);
                case 62 -> {
                    try { color = ACI_TO_HEX.getOrDefault(Math.abs(Integer.parseInt(v)), null); } catch (NumberFormatException ignored) {}
                }
                case 10 -> x1 = parseD(v);
                case 20 -> y1 = parseD(v);
                case 11 -> x2 = parseD(v);
                case 21 -> y2 = parseD(v);
            }
            i++;
        }
        if (Math.hypot(x2 - x1, y2 - y1) > 1e-6) {
            out.lines.add(new LineEntity(uid("ln"), x1, y1, x2, y2, layer, lt, color, 0.0, "dxf", 1.0));
        }
        return i;
    }

    private static int parsePoint(List<int[]> codes, List<String> vals, int i, ImportResult out) {
        double x = 0, y = 0, z = 0;
        String layer = "POINTS";
        while (i < codes.size() && codes.get(i)[0] != 0) {
            int c = codes.get(i)[0];
            String v = vals.get(i);
            switch (c) {
                case 8 -> layer = v.toUpperCase(Locale.US);
                case 10 -> x = parseD(v);
                case 20 -> y = parseD(v);
                case 30 -> z = parseD(v);
            }
            i++;
        }
        out.points.add(new PointEntity(uid("pt"), x, y, z, "DXF", layer));
        return i;
    }

    private static int parseText(List<int[]> codes, List<String> vals, int i, ImportResult out) {
        double x = 0, y = 0, h = 6.0;
        String layer = "ANNOT", text = "";
        while (i < codes.size() && codes.get(i)[0] != 0) {
            int c = codes.get(i)[0];
            String v = vals.get(i);
            switch (c) {
                case 8 -> layer = v.toUpperCase(Locale.US);
                case 10 -> x = parseD(v);
                case 20 -> y = parseD(v);
                case 40 -> h = Math.max(1.0, parseD(v));
                case 1 -> text = v;
            }
            i++;
        }
        if (!text.isBlank()) {
            out.annotations.add(new AnnotationEntity(uid("ann"), "TEXT", x, y, x, y, 0, text, h, layer));
        }
        return i;
    }

    private static int parseLwPolyline(List<int[]> codes, List<String> vals, int i, ImportResult out) {
        String layer = "0", lt = "BYLAYER";
        boolean closed = false;
        List<double[]> verts = new ArrayList<>();
        Double pendingX = null;
        while (i < codes.size() && codes.get(i)[0] != 0) {
            int c = codes.get(i)[0];
            String v = vals.get(i);
            switch (c) {
                case 8 -> layer = v.toUpperCase(Locale.US);
                case 6 -> lt = v.toUpperCase(Locale.US);
                case 70 -> {
                    try { closed = (Integer.parseInt(v) & 1) != 0; } catch (NumberFormatException ignored) {}
                }
                case 10 -> pendingX = parseD(v);
                case 20 -> {
                    if (pendingX != null) {
                        verts.add(new double[]{pendingX, parseD(v)});
                        pendingX = null;
                    }
                }
            }
            i++;
        }
        for (int k = 0; k + 1 < verts.size(); k++) {
            double[] a = verts.get(k), b = verts.get(k + 1);
            if (Math.hypot(b[0] - a[0], b[1] - a[1]) > 1e-6) {
                out.lines.add(new LineEntity(uid("ln"), a[0], a[1], b[0], b[1], layer, lt, null, 0.0, "dxf", 1.0));
            }
        }
        if (closed && verts.size() >= 3) {
            double[] a = verts.get(verts.size() - 1), b = verts.get(0);
            if (Math.hypot(b[0] - a[0], b[1] - a[1]) > 1e-6) {
                out.lines.add(new LineEntity(uid("ln"), a[0], a[1], b[0], b[1], layer, lt, null, 0.0, "dxf", 1.0));
            }
        }
        return i;
    }

    private static int skipEntity(List<int[]> codes, int i) {
        while (i < codes.size() && codes.get(i)[0] != 0) i++;
        return i;
    }

    private static int hexToAci(String hex) {
        if (hex == null) return 7;
        return switch (hex.toLowerCase(Locale.US)) {
            case "#ef4444", "#f87171" -> 1;
            case "#facc15", "#eab308", "#fbbf24" -> 2;
            case "#22c55e", "#4ade80" -> 3;
            case "#38bdf8", "#22d3ee", "#0ea5e9" -> 4;
            case "#3b82f6", "#60a5fa" -> 5;
            case "#ec4899", "#f472b6" -> 6;
            case "#94a3b8", "#64748b" -> 8;
            case "#fb923c", "#f59e0b" -> 30;
            default -> 7;
        };
    }

    private static void pair(StringBuilder sb, int code, String val) {
        sb.append(code).append('\n').append(val).append('\n');
    }

    private static double parseD(String s) {
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return 0.0; }
    }

    private static String fmt(double v) {
        return String.format(Locale.US, "%.4f", v);
    }

    private static String uid(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
