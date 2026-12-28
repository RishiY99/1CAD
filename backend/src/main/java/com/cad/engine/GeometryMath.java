package com.cad.engine;

import com.cad.model.BoundingBox;

/**
 * Pure 2D CAD computational geometry primitives.
 */
public final class GeometryMath {
    private GeometryMath() {}

    /**
     * Exact Liang-Barsky line segment clipping against an axis-aligned rectangle.
     * Returns double[4] {cx1, cy1, cx2, cy2} or null if fully outside.
     */
    public static double[] clipSegment(double x1, double y1, double x2, double y2, BoundingBox box) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double t0 = 0.0;
        double t1 = 1.0;

        double[] p = {-dx, dx, -dy, dy};
        double[] q = {x1 - box.minX(), box.maxX() - x1, y1 - box.minY(), box.maxY() - y1};

        for (int i = 0; i < 4; i++) {
            if (Math.abs(p[i]) < 1e-12) {
                if (q[i] < 0.0) return null;
            } else {
                double r = q[i] / p[i];
                if (p[i] < 0.0) {
                    if (r > t1) return null;
                    if (r > t0) t0 = r;
                } else {
                    if (r < t0) return null;
                    if (r < t1) t1 = r;
                }
            }
        }
        return new double[]{
                x1 + t0 * dx,
                y1 + t0 * dy,
                x1 + t1 * dx,
                y1 + t1 * dy
        };
    }

    public static boolean segmentIntersectsBox(double x1, double y1, double x2, double y2, BoundingBox box) {
        return clipSegment(x1, y1, x2, y2, box) != null;
    }

    /**
     * Proper line segment intersection excluding shared endpoint touches unless strict is false.
     * Returns {ix, iy} or null if parallel/disjoint.
     */
    public static double[] segmentIntersection(double x1, double y1, double x2, double y2,
                                               double x3, double y3, double x4, double y4) {
        double d1x = x2 - x1, d1y = y2 - y1;
        double d2x = x4 - x3, d2y = y4 - y3;
        double denom = d1x * d2y - d1y * d2x;
        if (Math.abs(denom) < 1e-9) return null;

        double rx = x3 - x1, ry = y3 - y1;
        double u = (rx * d2y - ry * d2x) / denom;
        double v = (rx * d1y - ry * d1x) / denom;
        if (u >= -1e-6 && u <= 1.0 + 1e-6 && v >= -1e-6 && v <= 1.0 + 1e-6) {
            return new double[]{x1 + u * d1x, y1 + u * d1y};
        }
        return null;
    }

    /**
     * Returns closest point on segment (x1,y1)-(x2,y2) to point (px,py) as {cx, cy, t, dist}.
     */
    public static double[] closestPointOnSegment(double px, double py,
                                                 double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double lenSq = dx * dx + dy * dy;
        if (lenSq < 1e-12) {
            return new double[]{x1, y1, 0.0, Math.hypot(px - x1, py - y1)};
        }
        double t = ((px - x1) * dx + (py - y1) * dy) / lenSq;
        if (t < 0.0) t = 0.0;
        else if (t > 1.0) t = 1.0;
        double cx = x1 + t * dx;
        double cy = y1 + t * dy;
        return new double[]{cx, cy, t, Math.hypot(px - cx, py - cy)};
    }

    /**
     * Returns perpendicular foot from anchor (ax,ay) onto segment (x1,y1)-(x2,y2)
     * if the foot lies on the segment (0 <= t <= 1), else null.
     */
    public static double[] perpendicularFoot(double ax, double ay,
                                             double x1, double y1, double x2, double y2) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double lenSq = dx * dx + dy * dy;
        if (lenSq < 1e-12) return null;
        double t = ((ax - x1) * dx + (ay - y1) * dy) / lenSq;
        if (t < -1e-4 || t > 1.0 + 1e-4) return null;
        return new double[]{x1 + t * dx, y1 + t * dy};
    }

    public static double distanceToSegment(double px, double py,
                                           double x1, double y1, double x2, double y2) {
        return closestPointOnSegment(px, py, x1, y1, x2, y2)[3];
    }
}
