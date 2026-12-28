package com.cad.tools;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dynamic tool-management system that loads CAD tool computation modules on demand
 * through child-first URLClassLoaders and automatically unloads idle modules after
 * a configurable TTL to optimize memory utilization.
 */
public class DynamicToolManager {

    /**
     * Child-first ClassLoader for plugin packages ("com.cad.plugin.*") so each load
     * creates a fresh class definition that becomes eligible for GC when closed/unloaded.
     * Shared API interfaces ("com.cad.tools.*", "com.cad.model.*") delegate to parent.
     */
    private static final class ToolPluginClassLoader extends URLClassLoader {
        private final String pluginPrefix;

        ToolPluginClassLoader(URL[] urls, ClassLoader parent, String pluginPrefix) {
            super(urls, parent);
            this.pluginPrefix = pluginPrefix;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                if (name.startsWith(pluginPrefix)) {
                    try {
                        Class<?> c = findClass(name);
                        if (resolve) resolveClass(c);
                        return c;
                    } catch (ClassNotFoundException ignored) {
                        // Fall back to parent only if not found in plugin URL
                    }
                }
                return super.loadClass(name, resolve);
            }
        }
    }

    private static final class LoadedEntry {
        final CadToolModule module;
        final URLClassLoader classLoader;

        LoadedEntry(CadToolModule module, URLClassLoader classLoader) {
            this.module = module;
            this.classLoader = classLoader;
        }
    }

    private final Map<String, ToolDescriptor> descriptors = new ConcurrentHashMap<>();
    private final Map<String, LoadedEntry> loaded = new ConcurrentHashMap<>();
    private final AtomicInteger loaderSeq = new AtomicInteger(0);
    private final ScheduledExecutorService reaper;
    private final URL[] pluginUrls;

    private volatile long defaultIdleTimeoutSeconds = 30L;

    public DynamicToolManager() {
        this.pluginUrls = resolveCodeSourceUrls();
        // Register the single verification tool in UNLOADED state initially
        register("line", "Line Tool", "com.cad.plugin.LineToolModule", defaultIdleTimeoutSeconds);

        this.reaper = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "cad-tool-reaper");
            t.setDaemon(true);
            return t;
        });
        this.reaper.scheduleAtFixedRate(this::evictIdleModules, 2, 2, TimeUnit.SECONDS);
    }

    private static URL[] resolveCodeSourceUrls() {
        try {
            URL loc = DynamicToolManager.class.getProtectionDomain().getCodeSource().getLocation();
            if (loc != null) {
                return new URL[]{loc};
            }
        } catch (Exception ignored) {}
        return new URL[0];
    }

    public void register(String id, String displayName, String className, long idleTimeoutSeconds) {
        ToolDescriptor d = new ToolDescriptor();
        d.id = id;
        d.displayName = displayName;
        d.className = className;
        d.state = "UNLOADED";
        d.version = "1.0.0";
        d.idleTimeoutSeconds = Math.max(5L, idleTimeoutSeconds);
        d.lastUnloadReason = "initial (lazy)";
        descriptors.put(id, d);
    }

    public synchronized ToolDescriptor loadTool(String toolId) {
        ToolDescriptor d = descriptors.get(toolId);
        if (d == null) {
            throw new IllegalArgumentException("Unknown tool module: " + toolId);
        }
        LoadedEntry existing = loaded.get(toolId);
        if (existing != null) {
            d.lastUsedAt = System.currentTimeMillis();
            return snapshotOf(d);
        }

        long t0 = System.nanoTime();
        Runtime rt = Runtime.getRuntime();
        long heapBefore = rt.totalMemory() - rt.freeMemory();

        try {
            ToolPluginClassLoader cl = new ToolPluginClassLoader(
                    pluginUrls,
                    DynamicToolManager.class.getClassLoader(),
                    "com.cad.plugin."
            );
            Class<?> cls = Class.forName(d.className, true, cl);
            Object instance = cls.getDeclaredConstructor().newInstance();
            if (!(instance instanceof CadToolModule module)) {
                cl.close();
                throw new IllegalStateException(d.className + " does not implement CadToolModule");
            }
            module.onLoad();
            int seq = loaderSeq.incrementAndGet();
            long now = System.currentTimeMillis();
            long heapAfter = rt.totalMemory() - rt.freeMemory();

            loaded.put(toolId, new LoadedEntry(module, cl));
            d.state = "LOADED";
            d.version = module.version();
            d.loadCount++;
            d.loadedAt = now;
            d.lastUsedAt = now;
            d.lastLoadMs = (System.nanoTime() - t0) / 1_000_000.0;
            d.classLoaderTag = "ToolCL#" + seq + "@" + Integer.toHexString(System.identityHashCode(cl));
            d.estimatedHeapDeltaBytes = Math.max(0L, heapAfter - heapBefore);
            d.lastUnloadReason = null;
            return snapshotOf(d);
        } catch (Exception e) {
            throw new RuntimeException("Failed to dynamically load tool '" + toolId + "': " + e.getMessage(), e);
        }
    }

    public synchronized ToolDescriptor unloadTool(String toolId, String reason) {
        ToolDescriptor d = descriptors.get(toolId);
        if (d == null) {
            throw new IllegalArgumentException("Unknown tool module: " + toolId);
        }
        LoadedEntry entry = loaded.remove(toolId);
        if (entry != null) {
            try {
                entry.module.onUnload();
            } catch (Exception ignored) {}
            try {
                entry.classLoader.close();
            } catch (IOException ignored) {}
            d.state = "UNLOADED";
            d.unloadCount++;
            d.lastUnloadAt = System.currentTimeMillis();
            d.idleRemainingSeconds = 0;
            d.classLoaderTag = null;
            d.lastUnloadReason = reason != null ? reason : "manual";
            // Encourage classloader reclamation asynchronously without blocking HTTP calls
            CompletableFuture.runAsync(System::gc);
        }
        return snapshotOf(d);
    }

    /**
     * Acquires the loaded tool module, loading it on demand if currently UNLOADED,
     * and refreshes its idle timer.
     */
    public synchronized CadToolModule acquire(String toolId) {
        LoadedEntry entry = loaded.get(toolId);
        if (entry == null) {
            loadTool(toolId);
            entry = loaded.get(toolId);
        }
        ToolDescriptor d = descriptors.get(toolId);
        if (d != null) {
            d.lastUsedAt = System.currentTimeMillis();
            d.executionCount++;
        }
        return entry.module;
    }

    public synchronized void touch(String toolId) {
        ToolDescriptor d = descriptors.get(toolId);
        if (d != null && "LOADED".equals(d.state)) {
            d.lastUsedAt = System.currentTimeMillis();
        }
    }

    public synchronized void setIdleTimeoutSeconds(long seconds) {
        long clamped = Math.max(5L, Math.min(3600L, seconds));
        this.defaultIdleTimeoutSeconds = clamped;
        for (ToolDescriptor d : descriptors.values()) {
            d.idleTimeoutSeconds = clamped;
        }
    }

    public long getIdleTimeoutSeconds() {
        return defaultIdleTimeoutSeconds;
    }

    public synchronized List<ToolDescriptor> listTools() {
        List<ToolDescriptor> out = new ArrayList<>();
        for (ToolDescriptor d : descriptors.values()) {
            out.add(snapshotOf(d));
        }
        out.sort(Comparator.comparing(a -> a.id));
        return out;
    }

    public synchronized ToolDescriptor getTool(String toolId) {
        ToolDescriptor d = descriptors.get(toolId);
        return d == null ? null : snapshotOf(d);
    }

    public void shutdown() {
        reaper.shutdownNow();
        for (String id : new ArrayList<>(loaded.keySet())) {
            unloadTool(id, "shutdown");
        }
    }

    private synchronized void evictIdleModules() {
        long now = System.currentTimeMillis();
        for (String id : new ArrayList<>(loaded.keySet())) {
            ToolDescriptor d = descriptors.get(id);
            if (d == null) continue;
            long idleMs = now - d.lastUsedAt;
            if (idleMs >= d.idleTimeoutSeconds * 1000L) {
                unloadTool(id, "auto-evicted after " + d.idleTimeoutSeconds + "s idle");
            }
        }
    }

    private ToolDescriptor snapshotOf(ToolDescriptor d) {
        ToolDescriptor copy = d.copy();
        if ("LOADED".equals(copy.state)) {
            long elapsedSec = (System.currentTimeMillis() - d.lastUsedAt) / 1000L;
            copy.idleRemainingSeconds = Math.max(0L, d.idleTimeoutSeconds - elapsedSec);
        } else {
            copy.idleRemainingSeconds = 0L;
        }
        return copy;
    }
}
