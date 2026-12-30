import type { ChunkCacheStats, ChunkPayload } from './types';

const DB_NAME = 'draftcore-cad-chunks';
const DB_VERSION = 1;
const STORE_NAME = 'chunks';

export const DEFAULT_CHUNK_SIZE = 200;
export const DEFAULT_CACHE_TTL_MS = 5 * 60 * 1000; // 5 minutes temporary retention
export const DEFAULT_MAX_CACHED_CHUNKS = 128;

export interface CachedChunkRecord extends ChunkPayload {
  epoch: number;
  fetchedAt: number;
  lastAccessedAt: number;
  approxBytes: number;
}

export interface CacheLookupResult {
  fresh: Map<string, CachedChunkRecord>;
  missingKeys: string[];
  expiredRemoved: number;
}

function openDatabase(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === 'undefined') {
    return Promise.resolve(null);
  }
  return new Promise((resolve) => {
    try {
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(STORE_NAME)) {
          const store = db.createObjectStore(STORE_NAME, { keyPath: 'key' });
          store.createIndex('lastAccessedAt', 'lastAccessedAt', { unique: false });
          store.createIndex('fetchedAt', 'fetchedAt', { unique: false });
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
      req.onblocked = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

function estimateBytes(chunk: ChunkPayload): number {
  return (
    128 +
    chunk.lines.length * 190 +
    chunk.points.length * 96 +
    chunk.annotations.length * 140
  );
}

/**
 * Temporary IndexedDB-backed spatial chunk cache with a bounded in-memory mirror
 * for smooth 60fps panning/zooming.
 *
 * - Entries expire automatically after `ttlMs` (default 5 min).
 * - Least-recently-used entries are evicted once `maxChunks` is exceeded.
 * - `epoch` tracks global drawing replacements (clear / stress test / DXF replace)
 *   so stale chunks from an older drawing are immediately discarded.
 * - Falls back gracefully to the in-memory Map if IndexedDB is unavailable.
 */
class ChunkCacheManager {
  private dbPromise: Promise<IDBDatabase | null> | null = null;
  private memory = new Map<string, CachedChunkRecord>();
  private emptyKeys = new Set<string>();
  private hydrated = false;
  private hydratePromise: Promise<void> | null = null;
  private currentEpoch: number | null = null;
  private hits = 0;
  private misses = 0;
  private storageBackend: 'indexeddb' | 'memory' = 'indexeddb';

  private getDb(): Promise<IDBDatabase | null> {
    if (!this.dbPromise) {
      this.dbPromise = openDatabase().then((db) => {
        this.storageBackend = db ? 'indexeddb' : 'memory';
        return db;
      });
    }
    return this.dbPromise;
  }

  getEpoch(): number | null {
    return this.currentEpoch;
  }

  isHydrated(): boolean {
    return this.hydrated;
  }

  async hydrate(ttlMs = DEFAULT_CACHE_TTL_MS): Promise<void> {
    if (this.hydrated) return;
    if (this.hydratePromise) return this.hydratePromise;

    this.hydratePromise = (async () => {
      const db = await this.getDb();
      if (!db) {
        this.hydrated = true;
        return;
      }

      const now = Date.now();
      const expiredKeys: string[] = [];
      await new Promise<void>((resolve) => {
        try {
          const tx = db.transaction(STORE_NAME, 'readonly');
          const store = tx.objectStore(STORE_NAME);
          const req = store.openCursor();
          req.onsuccess = () => {
            const cursor = req.result;
            if (!cursor) {
              resolve();
              return;
            }
            const rec = cursor.value as CachedChunkRecord;
            if (!rec || now - rec.fetchedAt > ttlMs) {
              if (rec?.key) expiredKeys.push(rec.key);
            } else {
              this.memory.set(rec.key, rec);
              if (this.currentEpoch === null || rec.epoch > this.currentEpoch) {
                this.currentEpoch = rec.epoch;
              }
            }
            cursor.continue();
          };
          req.onerror = () => resolve();
        } catch {
          resolve();
        }
      });

      if (expiredKeys.length > 0) {
        void this.deleteFromDb(expiredKeys);
      }
      this.hydrated = true;
    })();

    return this.hydratePromise;
  }

  /**
   * Synchronous lookup against the in-memory mirror of IndexedDB for zero-latency
   * pan/zoom rendering.
   */
  lookupSync(keys: string[], ttlMs: number): CacheLookupResult {
    const now = Date.now();
    const fresh = new Map<string, CachedChunkRecord>();
    const missingKeys: string[] = [];
    const expiredKeys: string[] = [];

    for (const key of keys) {
      const rec = this.memory.get(key);
      if (rec) {
        if (now - rec.fetchedAt > ttlMs) {
          this.memory.delete(key);
          expiredKeys.push(key);
          missingKeys.push(key);
        } else {
          rec.lastAccessedAt = now;
          fresh.set(key, rec);
        }
      } else if (!this.emptyKeys.has(key)) {
        missingKeys.push(key);
      }
    }

    if (expiredKeys.length > 0) {
      void this.deleteFromDb(expiredKeys);
    }

    return { fresh, missingKeys, expiredRemoved: expiredKeys.length };
  }

  getKnownVersions(keys: string[], ttlMs: number): Record<string, number> {
    const now = Date.now();
    const versions: Record<string, number> = {};
    for (const key of keys) {
      const rec = this.memory.get(key);
      if (rec && now - rec.fetchedAt <= ttlMs) {
        versions[key] = rec.version;
      }
    }
    return versions;
  }

  recordHits(count: number): void {
    this.hits += count;
  }

  recordMisses(count: number): void {
    this.misses += count;
  }

  markEmptyKeys(requestedKeys: string[], visibleKeys: Set<string>): void {
    for (const key of requestedKeys) {
      if (!visibleKeys.has(key) && !this.memory.has(key)) {
        this.emptyKeys.add(key);
      }
    }
    // Keep empty key set bounded
    if (this.emptyKeys.size > 4096) {
      this.emptyKeys.clear();
    }
  }

  clearEmptyKeys(): void {
    this.emptyKeys.clear();
  }

  async setEpoch(epoch: number): Promise<boolean> {
    if (this.currentEpoch !== null && this.currentEpoch !== epoch) {
      await this.clearAll();
      this.currentEpoch = epoch;
      return true;
    }
    this.currentEpoch = epoch;
    return false;
  }

  /**
   * Stores fetched chunks into both the in-memory mirror and IndexedDB, enforcing
   * TTL cleanup and LRU eviction at `maxChunks`.
   */
  async putChunks(
    chunks: ChunkPayload[],
    epoch: number,
    ttlMs = DEFAULT_CACHE_TTL_MS,
    maxChunks = DEFAULT_MAX_CACHED_CHUNKS
  ): Promise<void> {
    const now = Date.now();
    const records: CachedChunkRecord[] = [];
    for (const chunk of chunks) {
      const rec: CachedChunkRecord = {
        ...chunk,
        epoch,
        fetchedAt: now,
        lastAccessedAt: now,
        approxBytes: estimateBytes(chunk),
      };
      this.memory.set(chunk.key, rec);
      this.emptyKeys.delete(chunk.key);
      records.push(rec);
    }

    // Evict expired first, then LRU beyond maxChunks
    const toDelete: string[] = [];
    for (const [key, rec] of this.memory.entries()) {
      if (now - rec.fetchedAt > ttlMs) {
        this.memory.delete(key);
        toDelete.push(key);
      }
    }
    if (this.memory.size > maxChunks) {
      const sorted = Array.from(this.memory.values()).sort(
        (a, b) => a.lastAccessedAt - b.lastAccessedAt
      );
      const excess = this.memory.size - maxChunks;
      for (let i = 0; i < excess; i++) {
        const key = sorted[i].key;
        this.memory.delete(key);
        toDelete.push(key);
      }
    }

    const db = await this.getDb();
    if (!db) return;

    await new Promise<void>((resolve) => {
      try {
        const tx = db.transaction(STORE_NAME, 'readwrite');
        const store = tx.objectStore(STORE_NAME);
        for (const rec of records) {
          store.put(rec);
        }
        for (const key of toDelete) {
          store.delete(key);
        }
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      } catch {
        resolve();
      }
    });
  }

  /**
   * Refreshes `fetchedAt` / `lastAccessedAt` for chunks the server confirmed
   * are unchanged (notModifiedKeys), extending their temporary TTL without
   * re-downloading geometry.
   */
  async touchChunks(keys: string[]): Promise<void> {
    if (keys.length === 0) return;
    const now = Date.now();
    const updated: CachedChunkRecord[] = [];
    for (const key of keys) {
      const rec = this.memory.get(key);
      if (rec) {
        rec.fetchedAt = now;
        rec.lastAccessedAt = now;
        updated.push(rec);
      }
    }
    if (updated.length === 0) return;

    const db = await this.getDb();
    if (!db) return;
    await new Promise<void>((resolve) => {
      try {
        const tx = db.transaction(STORE_NAME, 'readwrite');
        const store = tx.objectStore(STORE_NAME);
        for (const rec of updated) {
          store.put(rec);
        }
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      } catch {
        resolve();
      }
    });
  }

  async invalidateKeys(keys: string[]): Promise<void> {
    if (keys.length === 0) return;
    for (const key of keys) {
      this.memory.delete(key);
      this.emptyKeys.delete(key);
    }
    await this.deleteFromDb(keys);
  }

  async clearAll(): Promise<void> {
    this.memory.clear();
    this.emptyKeys.clear();
    this.hits = 0;
    this.misses = 0;

    const db = await this.getDb();
    if (!db) return;
    await new Promise<void>((resolve) => {
      try {
        const tx = db.transaction(STORE_NAME, 'readwrite');
        tx.objectStore(STORE_NAME).clear();
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      } catch {
        resolve();
      }
    });
  }

  pruneExpired(ttlMs = DEFAULT_CACHE_TTL_MS): number {
    const now = Date.now();
    const expired: string[] = [];
    for (const [key, rec] of this.memory.entries()) {
      if (now - rec.fetchedAt > ttlMs) {
        this.memory.delete(key);
        expired.push(key);
      }
    }
    if (expired.length > 0) {
      void this.deleteFromDb(expired);
    }
    return expired.length;
  }

  getStats(ttlMs = DEFAULT_CACHE_TTL_MS): ChunkCacheStats {
    this.pruneExpired(ttlMs);
    let approxBytes = 0;
    for (const rec of this.memory.values()) {
      approxBytes += rec.approxBytes;
    }
    return {
      backend: this.storageBackend,
      cachedChunks: this.memory.size,
      approxBytes,
      hits: this.hits,
      misses: this.misses,
      epoch: this.currentEpoch,
    };
  }

  getChunksSnapshot(keys: string[]): CachedChunkRecord[] {
    const list: CachedChunkRecord[] = [];
    for (const key of keys) {
      const rec = this.memory.get(key);
      if (rec) list.push(rec);
    }
    return list;
  }

  private async deleteFromDb(keys: string[]): Promise<void> {
    const db = await this.getDb();
    if (!db || keys.length === 0) return;
    await new Promise<void>((resolve) => {
      try {
        const tx = db.transaction(STORE_NAME, 'readwrite');
        const store = tx.objectStore(STORE_NAME);
        for (const key of keys) {
          store.delete(key);
        }
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      } catch {
        resolve();
      }
    });
  }
}

export const chunkCache = new ChunkCacheManager();
