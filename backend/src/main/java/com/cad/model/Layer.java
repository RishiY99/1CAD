package com.cad.model;

/**
 * CAD layer definition with visibility, lock, color, linetype, and lineweight.
 */
public class Layer {
    public String id;
    public String name;
    public String color;
    public String linetype;
    public boolean visible;
    public boolean locked;
    public double lineweight;

    public Layer() {}

    public Layer(String id, String name, String color, String linetype, boolean visible, boolean locked, double lineweight) {
        this.id = id;
        this.name = name;
        this.color = color;
        this.linetype = linetype;
        this.visible = visible;
        this.locked = locked;
        this.lineweight = lineweight;
    }

    public Layer copy() {
        return new Layer(id, name, color, linetype, visible, locked, lineweight);
    }
}
