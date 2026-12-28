package com.cad.model;

/**
 * Discrete spatial tile coordinate key in world space.
 */
public record ChunkKey(int cx, int cy) {
    @Override
    public String toString() {
        return cx + ":" + cy;
    }
}
