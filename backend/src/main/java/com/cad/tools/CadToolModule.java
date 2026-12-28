package com.cad.tools;

import com.cad.model.LineEntity;

import java.util.Map;

/**
 * Contract for dynamically loaded CAD tool modules.
 * Each tool implementation lives in a separate plugin package loaded via a
 * child-first URLClassLoader on demand and closed/unloaded when idle.
 */
public interface CadToolModule {
    String id();
    String displayName();
    String version();

    /** Called once immediately after the classloader instantiates this module. */
    void onLoad();

    /**
     * Executes the tool operation to construct geometry on the drawing.
     * For the single-tool verification build, the "line" module handles
     * line creation, constraint computation, and metadata enrichment.
     */
    LineEntity createEntity(String id, Map<String, Object> params, String defaultLayerId);

    /**
     * Computes server-side preview geometry metrics (length, angle, dx, dy, constrained end).
     */
    Map<String, Object> computePreview(Map<String, Object> params);

    /** Called before closing the classloader so the module can release resources. */
    void onUnload();
}
