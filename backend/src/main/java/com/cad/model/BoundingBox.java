package com.cad.model;

/**
 * Axis-aligned 2D bounding box in world coordinates.
 */
public record BoundingBox(double minX, double minY, double maxX, double maxY) {
    public boolean intersects(BoundingBox other) {
        return this.minX <= other.maxX && this.maxX >= other.minX
                && this.minY <= other.maxY && this.maxY >= other.minY;
    }

    public boolean contains(double x, double y) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY;
    }

    public boolean containsBox(BoundingBox other) {
        return other.minX >= minX && other.maxX <= maxX
                && other.minY >= minY && other.maxY <= maxY;
    }

    public double width() {
        return Math.max(0.0, maxX - minX);
    }

    public double height() {
        return Math.max(0.0, maxY - minY);
    }

    public BoundingBox expand(double margin) {
        return new BoundingBox(minX - margin, minY - margin, maxX + margin, maxY + margin);
    }

    public static BoundingBox ofSegment(double x1, double y1, double x2, double y2) {
        return new BoundingBox(
                Math.min(x1, x2), Math.min(y1, y2),
                Math.max(x1, x2), Math.max(y1, y2)
        );
    }
}
