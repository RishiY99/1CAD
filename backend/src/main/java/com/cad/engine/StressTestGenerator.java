package com.cad.engine;

import com.cad.model.AnnotationEntity;
import com.cad.model.Layer;
import com.cad.model.LineEntity;
import com.cad.model.PointEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/**
 * Generates realistic starter architectural blueprints and 10k-50k+ line stress-test
 * drawings to verify spatial chunking, partial viewport loading, LOD culling,
 * dirty-region recalculation, and chunk-local OSNAP speed.
 */
public final class StressTestGenerator {
    private StressTestGenerator() {}

    public static final class SampleBundle {
        public final List<Layer> layers = new ArrayList<>();
        public final List<LineEntity> lines = new ArrayList<>();
        public final List<PointEntity> points = new ArrayList<>();
        public final List<AnnotationEntity> annotations = new ArrayList<>();
    }

    /**
     * Generates a crisp starter architectural studio floorplan built purely from LINE entities,
     * custom .lin linetypes, survey control points, and scale-aware dimensions/labels.
     */
    public static SampleBundle createStarterBlueprint() {
        SampleBundle b = new SampleBundle();

        // Outer structural walls (240 x 160)
        addRectLines(b.lines, 0, 0, 240, 160, "WALLS", "CONTINUOUS", 2.0, "sample");
        // Wall thickness offset (inner shell = 8 units)
        addRectLines(b.lines, 8, 8, 232, 152, "WALLS", "CONTINUOUS", 1.5, "sample");

        // Interior room partitions
        addLine(b.lines, 112, 8, 112, 108, "WALLS", "CONTINUOUS", 1.5, "sample");
        addLine(b.lines, 116, 8, 116, 108, "WALLS", "CONTINUOUS", 1.5, "sample");
        addLine(b.lines, 116, 80, 232, 80, "WALLS", "CONTINUOUS", 1.5, "sample");
        addLine(b.lines, 116, 84, 232, 84, "WALLS", "CONTINUOUS", 1.5, "sample");
        addLine(b.lines, 8, 108, 92, 108, "WALLS", "CONTINUOUS", 1.5, "sample");
        addLine(b.lines, 8, 112, 92, 112, "WALLS", "CONTINUOUS", 1.5, "sample");

        // Centerline axes (CENTER .lin linetype)
        addLine(b.lines, -24, 80, 264, 80, "CENTER", "CENTER", 1.0, "sample");
        addLine(b.lines, 114, -22, 114, 182, "CENTER", "CENTER", 1.0, "sample");
        addLine(b.lines, -24, 0, 264, 0, "CENTER", "CENTER", 0.9, "sample");
        addLine(b.lines, -24, 160, 264, 160, "CENTER", "CENTER", 0.9, "sample");

        // Hidden roof overhang / MEP soffit (DASHED / HIDDEN .lin linetype)
        addRectLines(b.lines, -14, -14, 254, 174, "HIDDEN", "HIDDEN", 1.0, "sample");

        // Studio drafting desk & conference table (FURNITURE)
        addRectLines(b.lines, 24, 24, 86, 52, "FURNITURE", "CONTINUOUS", 1.1, "sample");
        addLine(b.lines, 24, 38, 86, 38, "FURNITURE", "DASHED", 0.9, "sample");
        addRectLines(b.lines, 144, 28, 208, 62, "FURNITURE", "CONTINUOUS", 1.1, "sample");
        addLine(b.lines, 144, 28, 208, 62, "FURNITURE", "DOTTED", 0.8, "sample");
        addLine(b.lines, 144, 62, 208, 28, "FURNITURE", "DOTTED", 0.8, "sample");

        // Structural steel diagonal bracing bay in utility room
        addRectLines(b.lines, 138, 102, 212, 138, "FURNITURE", "CONTINUOUS", 1.0, "sample");
        addLine(b.lines, 138, 102, 212, 138, "CENTER", "DASHDOT", 0.9, "sample");
        addLine(b.lines, 138, 138, 212, 102, "CENTER", "DASHDOT", 0.9, "sample");

        // Window openings (double sill glazing lines)
        addLine(b.lines, 34, 2.5, 86, 2.5, "ANNOT", "CONTINUOUS", 1.0, "sample");
        addLine(b.lines, 34, 5.5, 86, 5.5, "ANNOT", "CONTINUOUS", 1.0, "sample");
        addLine(b.lines, 150, 154.5, 206, 154.5, "ANNOT", "CONTINUOUS", 1.0, "sample");
        addLine(b.lines, 150, 157.5, 206, 157.5, "ANNOT", "CONTINUOUS", 1.0, "sample");

        // Survey control points
        b.points.add(new PointEntity(uid("pt"), 0, 0, 100.0, "BM-01", "POINTS"));
        b.points.add(new PointEntity(uid("pt"), 240, 0, 100.2, "BM-02", "POINTS"));
        b.points.add(new PointEntity(uid("pt"), 240, 160, 100.5, "BM-03", "POINTS"));
        b.points.add(new PointEntity(uid("pt"), 0, 160, 100.1, "BM-04", "POINTS"));
        b.points.add(new PointEntity(uid("pt"), 114, 80, 100.0, "CTR-0", "POINTS"));

        // Scale-aware dimensions & text annotations
        b.annotations.add(new AnnotationEntity(uid("ann"), "DIMENSION", 0, 0, 240, 0, -24, null, 7.0, "ANNOT"));
        b.annotations.add(new AnnotationEntity(uid("ann"), "DIMENSION", 240, 0, 240, 160, -26, null, 7.0, "ANNOT"));
        b.annotations.add(new AnnotationEntity(uid("ann"), "DIMENSION", 0, 0, 114, 0, 184, null, 6.0, "ANNOT"));
        b.annotations.add(new AnnotationEntity(uid("ann"), "TEXT", 32, 78, 32, 78, 0, "STUDIO BAY A", 7.0, "ANNOT"));
        b.annotations.add(new AnnotationEntity(uid("ann"), "TEXT", 142, 46, 142, 46, 0, "CONF. ROOM", 6.5, "ANNOT"));
        b.annotations.add(new AnnotationEntity(uid("ann"), "TEXT", 142, 122, 142, 122, 0, "LAB / CORE", 6.5, "ANNOT"));
        b.annotations.add(new AnnotationEntity(uid("ann"), "TEXT", 22, 134, 22, 134, 0, "CORRIDOR", 6.0, "ANNOT"));
        return b;
    }

    /**
     * Generates `targetCount` LINE entities distributed across many spatial chunks.
     * Pattern options: "grid" (architectural city/floorplan grid), "truss" (radial truss),
     * or "mixed" (multi-zone CAD sheet).
     */
    public static List<LineEntity> generateStressLines(int targetCount, String pattern) {
        int count = Math.max(500, Math.min(80_000, targetCount));
        String mode = (pattern == null ? "grid" : pattern.toLowerCase());
        List<LineEntity> lines = new ArrayList<>(count);
        Random rng = new Random(42L + count);

        switch (mode) {
            case "truss" -> {
                int rings = Math.max(8, (int) Math.sqrt(count / 24.0));
                int spokes = Math.max(24, count / (rings * 3));
                double maxRadius = rings * 48.0;
                for (int r = 1; r <= rings && lines.size() < count; r++) {
                    double rad = r * 48.0;
                    double prevRad = (r - 1) * 48.0;
                    String layer = (r % 5 == 0) ? "CENTER" : (r % 2 == 0 ? "WALLS" : "FURNITURE");
                    String ltype = (r % 5 == 0) ? "CENTER" : "BYLAYER";
                    for (int s = 0; s < spokes && lines.size() < count; s++) {
                        double a1 = (2.0 * Math.PI * s) / spokes;
                        double a2 = (2.0 * Math.PI * ((s + 1) % spokes)) / spokes;
                        double x1 = Math.cos(a1) * rad, y1 = Math.sin(a1) * rad;
                        double x2 = Math.cos(a2) * rad, y2 = Math.sin(a2) * rad;
                        addLine(lines, x1, y1, x2, y2, layer, ltype, 1.0, "stress");
                        if (lines.size() < count && r > 1) {
                            double px1 = Math.cos(a1) * prevRad, py1 = Math.sin(a1) * prevRad;
                            addLine(lines, px1, py1, x1, y1, "ANNOT", "BYLAYER", 0.8, "stress");
                        }
                        if (lines.size() < count && r > 1) {
                            double px1 = Math.cos(a1) * prevRad, py1 = Math.sin(a1) * prevRad;
                            addLine(lines, px1, py1, x2, y2, "HIDDEN", "DASHED", 0.7, "stress");
                        }
                    }
                }
                while (lines.size() < count) {
                    double a = rng.nextDouble() * Math.PI * 2.0;
                    double r1 = rng.nextDouble() * maxRadius;
                    double r2 = r1 + 10.0 + rng.nextDouble() * 45.0;
                    addLine(lines, Math.cos(a) * r1, Math.sin(a) * r1, Math.cos(a) * r2, Math.sin(a) * r2, "ANNOT", "BYLAYER", 0.8, "stress");
                }
            }
            case "mixed" -> {
                int half = (int) (count * 0.7);
                lines.addAll(generateCityBlocks(half, rng, 0, 0));
                int remaining = count - lines.size();
                // Diagonal structural zone shifted far right so partial chunk loading clearly splits zones
                double offsetX = 2400.0;
                for (int i = 0; i < remaining; i++) {
                    double bx = offsetX + (i % 40) * 55.0;
                    double by = (i / 40) * 42.0;
                    if (i % 3 == 0) {
                        addLine(lines, bx, by, bx + 48, by + 34, "CENTER", "DASHDOT", 0.8, "stress");
                    } else if (i % 3 == 1) {
                        addLine(lines, bx, by + 34, bx + 48, by, "HIDDEN", "HIDDEN", 0.8, "stress");
                    } else {
                        addLine(lines, bx, by, bx + 48, by, "WALLS", "CONTINUOUS", 1.0, "stress");
                    }
                }
            }
            default -> lines.addAll(generateCityBlocks(count, rng, 0, 0));
        }
        return lines;
    }

    private static List<LineEntity> generateCityBlocks(int count, Random rng, double originX, double originY) {
        List<LineEntity> lines = new ArrayList<>(count);
        // Each architectural block module adds ~10 lines across 140x110 units
        int modulesNeeded = Math.max(4, count / 10 + 1);
        int cols = (int) Math.ceil(Math.sqrt(modulesNeeded * 1.35));
        double stepX = 160.0;
        double stepY = 128.0;

        outer:
        for (int row = 0; ; row++) {
            for (int col = 0; col < cols; col++) {
                double bx = originX + col * stepX;
                double by = originY + row * stepY;

                // Outer room walls (4)
                addRectLines(lines, bx, by, bx + 132, by + 100, "WALLS", "CONTINUOUS", 1.2, "stress");
                if (lines.size() >= count) break outer;

                // Cross partition walls (2)
                double splitX = bx + 44 + (col % 3) * 18;
                double splitY = by + 40 + (row % 2) * 16;
                addLine(lines, splitX, by, splitX, by + 100, "WALLS", "CONTINUOUS", 1.0, "stress");
                addLine(lines, bx, splitY, bx + 132, splitY, "FURNITURE", "CONTINUOUS", 0.9, "stress");
                if (lines.size() >= count) break outer;

                // Structural hatch/brace lines (2)
                addLine(lines, bx + 8, by + 8, splitX - 6, splitY - 6, "HIDDEN", "DASHED", 0.8, "stress");
                addLine(lines, splitX + 8, by + 8, bx + 124, splitY - 6, "ANNOT", "CONTINUOUS", 0.7, "stress");
                if (lines.size() >= count) break outer;

                // Centerline axes (2)
                addLine(lines, bx - 6, by + 50, bx + 138, by + 50, "CENTER", "CENTER", 0.7, "stress");
                addLine(lines, bx + 66, by - 6, bx + 66, by + 106, "CENTER", "CENTER", 0.7, "stress");
                if (lines.size() >= count) break outer;

                // Subtle extra detail for denser modules
                if (lines.size() + 2 <= count && (row + col) % 2 == 0) {
                    double dx = 12 + rng.nextInt(14);
                    addLine(lines, bx + dx, splitY + 8, bx + dx + 24, splitY + 32, "FURNITURE", "DOTTED", 0.7, "stress");
                    addLine(lines, bx + dx + 24, splitY + 8, bx + dx, splitY + 32, "FURNITURE", "DOTTED", 0.7, "stress");
                }
            }
        }
        return lines.size() > count ? new ArrayList<>(lines.subList(0, count)) : lines;
    }

    private static void addRectLines(List<LineEntity> list, double x1, double y1, double x2, double y2,
                                     String layer, String linetype, double lw, String source) {
        addLine(list, x1, y1, x2, y1, layer, linetype, lw, source);
        addLine(list, x2, y1, x2, y2, layer, linetype, lw, source);
        addLine(list, x2, y2, x1, y2, layer, linetype, lw, source);
        addLine(list, x1, y2, x1, y1, layer, linetype, lw, source);
    }

    private static void addLine(List<LineEntity> list, double x1, double y1, double x2, double y2,
                                String layer, String linetype, double lw, String source) {
        list.add(new LineEntity(uid("ln"), x1, y1, x2, y2, layer, linetype, null, lw, source, 1.0));
    }

    private static String uid(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}
