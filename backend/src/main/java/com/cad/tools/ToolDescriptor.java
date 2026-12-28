package com.cad.tools;

/**
 * Live lifecycle and telemetry snapshot for a dynamically managed CAD tool module.
 */
public class ToolDescriptor {
    public String id;
    public String displayName;
    public String className;
    public String state; // "UNLOADED" | "LOADED"
    public String version;
    public int loadCount;
    public int unloadCount;
    public long executionCount;
    public long loadedAt;
    public long lastUsedAt;
    public long lastUnloadAt;
    public double lastLoadMs;
    public long idleTimeoutSeconds;
    public long idleRemainingSeconds;
    public String classLoaderTag;
    public long estimatedHeapDeltaBytes;
    public String lastUnloadReason;

    public ToolDescriptor() {}

    public ToolDescriptor copy() {
        ToolDescriptor d = new ToolDescriptor();
        d.id = this.id;
        d.displayName = this.displayName;
        d.className = this.className;
        d.state = this.state;
        d.version = this.version;
        d.loadCount = this.loadCount;
        d.unloadCount = this.unloadCount;
        d.executionCount = this.executionCount;
        d.loadedAt = this.loadedAt;
        d.lastUsedAt = this.lastUsedAt;
        d.lastUnloadAt = this.lastUnloadAt;
        d.lastLoadMs = this.lastLoadMs;
        d.idleTimeoutSeconds = this.idleTimeoutSeconds;
        d.idleRemainingSeconds = this.idleRemainingSeconds;
        d.classLoaderTag = this.classLoaderTag;
        d.estimatedHeapDeltaBytes = this.estimatedHeapDeltaBytes;
        d.lastUnloadReason = this.lastUnloadReason;
        return d;
    }
}
