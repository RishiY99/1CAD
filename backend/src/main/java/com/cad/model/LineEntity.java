package com.cad.model;

/**
 * Primary CAD line segment entity — the single foundational geometry primitive
 * used to verify dynamic tool loading, spatial chunking, projection, OSNAP,
 * dirty-region recalculation, DXF/.lin I/O, and AI sketch-to-CAD.
 */
public class LineEntity {
    public String id;
    public double x1;
    public double y1;
    public double x2;
    public double y2;
    public String layerId;
    public String linetype;      // null or "BYLAYER" inherits from layer
    public String colorOverride; // null or "BYLAYER" inherits from layer
    public double lineweight;    // in px/mm display weight
    public String source;        // "user", "sketch", "dxf", "stress", "sample"
    public double confidence;    // 0..1 (relevant for AI sketch-to-CAD lines)
    public long updatedAt;

    public LineEntity() {}

    public LineEntity(String id, double x1, double y1, double x2, double y2,
                      String layerId, String linetype, String colorOverride,
                      double lineweight, String source, double confidence) {
        this.id = id;
        this.x1 = x1;
        this.y1 = y1;
        this.x2 = x2;
        this.y2 = y2;
        this.layerId = layerId;
        this.linetype = linetype;
        this.colorOverride = colorOverride;
        this.lineweight = lineweight;
        this.source = source;
        this.confidence = confidence;
        this.updatedAt = System.currentTimeMillis();
    }

    public LineEntity copy() {
        LineEntity c = new LineEntity(id, x1, y1, x2, y2, layerId, linetype, colorOverride, lineweight, source, confidence);
        c.updatedAt = this.updatedAt;
        return c;
    }

    public BoundingBox bounds() {
        return BoundingBox.ofSegment(x1, y1, x2, y2);
    }

    public double length() {
        return Math.hypot(x2 - x1, y2 - y1);
    }

    public double angleDegrees() {
        double deg = Math.toDegrees(Math.atan2(y2 - y1, x2 - x1));
        return deg < 0 ? deg + 360.0 : deg;
    }

    public double midX() {
        return (x1 + x2) * 0.5;
    }

    public double midY() {
        return (y1 + y2) * 0.5;
    }
}
