package com.cad.model;

/**
 * Scale-aware annotation entity (TEXT or LINEAR DIMENSION) whose rendered size
 * scales proportionally with the user-selected annotation scale (e.g., 1:10 -> 10x).
 */
public class AnnotationEntity {
    public String id;
    public String kind;       // "TEXT" or "DIMENSION"
    public double x1;
    public double y1;
    public double x2;         // used for DIMENSION
    public double y2;         // used for DIMENSION
    public double offset;     // perpendicular dimension offset in world units
    public String text;       // label or computed value override
    public double baseHeight; // paper-space base text height (scaled by annotationScale)
    public String layerId;

    public AnnotationEntity() {}

    public AnnotationEntity(String id, String kind, double x1, double y1, double x2, double y2,
                            double offset, String text, double baseHeight, String layerId) {
        this.id = id;
        this.kind = kind;
        this.x1 = x1;
        this.y1 = y1;
        this.x2 = x2;
        this.y2 = y2;
        this.offset = offset;
        this.text = text;
        this.baseHeight = baseHeight;
        this.layerId = layerId;
    }

    public AnnotationEntity copy() {
        return new AnnotationEntity(id, kind, x1, y1, x2, y2, offset, text, baseHeight, layerId);
    }

    public BoundingBox bounds() {
        double pad = Math.max(20.0, Math.abs(offset) + baseHeight * 4.0);
        return BoundingBox.ofSegment(x1, y1, x2, y2).expand(pad);
    }
}
