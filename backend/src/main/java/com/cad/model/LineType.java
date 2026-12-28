package com.cad.model;

/**
 * Parsed AutoCAD .lin linetype definition.
 * Pattern elements follow AutoCAD conventions:
 *   > 0 : dash length
 *   < 0 : pen-up gap length (magnitude)
 *   = 0 : dot
 */
public class LineType {
    public String name;
    public String description;
    public double[] pattern;
    public boolean custom;

    public LineType() {}

    public LineType(String name, String description, double[] pattern, boolean custom) {
        this.name = name;
        this.description = description;
        this.pattern = pattern;
        this.custom = custom;
    }

    /**
     * Converts AutoCAD A-type dash/gap/dot array into Canvas setLineDash values.
     */
    public double[] toCanvasDash(double scale) {
        if (pattern == null || pattern.length == 0) {
            return new double[0];
        }
        double s = Math.max(0.25, scale);
        double[] dash = new double[pattern.length];
        for (int i = 0; i < pattern.length; i++) {
            double v = pattern[i];
            if (Math.abs(v) < 1e-6) {
                dash[i] = 1.5; // dot
            } else {
                dash[i] = Math.max(1.0, Math.abs(v) * s);
            }
        }
        // Canvas requires even-length array for balanced repeating patterns
        if (dash.length % 2 == 1) {
            double[] even = new double[dash.length * 2];
            System.arraycopy(dash, 0, even, 0, dash.length);
            System.arraycopy(dash, 0, even, dash.length, dash.length);
            return even;
        }
        return dash;
    }
}
