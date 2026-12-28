package com.cad.model;

/**
 * CAD point entity imported from CSV/XYZ/TXT point files or DXF POINT records.
 */
public class PointEntity {
    public String id;
    public double x;
    public double y;
    public double z;
    public String label;
    public String layerId;

    public PointEntity() {}

    public PointEntity(String id, double x, double y, double z, String label, String layerId) {
        this.id = id;
        this.x = x;
        this.y = y;
        this.z = z;
        this.label = label;
        this.layerId = layerId;
    }

    public PointEntity copy() {
        return new PointEntity(id, x, y, z, label, layerId);
    }
}
