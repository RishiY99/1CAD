import React, { useState } from 'react';
import {
  Cpu,
  Database,
  Eye,
  EyeOff,
  Lock,
  Plus,
  Trash2,
  Unlock,
} from 'lucide-react';
import type {
  ChunkCacheStats,
  DirtyReport,
  Layer,
  LineEntity,
  LineType,
  PendingLine,
  SnapModes,
  ToolDescriptor,
} from '../types';

interface RightInspectorProps {
  lineTool: ToolDescriptor | null;
  dirtyReport: DirtyReport | null;
  onLoadTool: () => void;
  onUnloadTool: () => void;
  onChangeTtl: (sec: number) => void;

  idbCacheEnabled: boolean;
  idbTtlSeconds: number;
  cacheStats: ChunkCacheStats;
  onToggleIdbCache: () => void;
  onChangeIdbTtl: (sec: number) => void;
  onClearIdbCache: () => void;

  pendingLines: PendingLine[];
  nowTick: number;
  onRetryFailedLines: () => void;
  onDiscardFailedLines: () => void;

  selectedEntity: { entity: LineEntity; length: number; angleDeg: number; chunks: string[] } | null;
  selectedCount: number;
  onUpdateLine: (id: string, patch: Partial<LineEntity>) => void;
  onDeleteSelected: () => void;

  layers: Layer[];
  activeLayerId: string;
  linetypes: LineType[];
  onSetActiveLayer: (id: string) => void;
  onToggleLayerVisible: (layer: Layer) => void;
  onToggleLayerLocked: (layer: Layer) => void;
  onUpdateLayerStyle: (layer: Layer, patch: Partial<Layer>) => void;
  onCreateLayer: (name: string, color: string, linetype: string) => void;
  onDeleteLayer: (id: string) => void;

  snapModes: SnapModes;
  onChangeSnapModes: (next: SnapModes) => void;
}

const LAYER_COLORS = ['#f8fafc', '#38bdf8', '#22c55e', '#fbbf24', '#ef4444', '#fb923c', '#2dd4bf', '#94a3b8'];

export const RightInspector: React.FC<RightInspectorProps> = ({
  lineTool,
  dirtyReport,
  onLoadTool,
  onUnloadTool,
  onChangeTtl,
  idbCacheEnabled,
  idbTtlSeconds,
  cacheStats,
  onToggleIdbCache,
  onChangeIdbTtl,
  onClearIdbCache,
  pendingLines,
  nowTick,
  onRetryFailedLines,
  onDiscardFailedLines,
  selectedEntity,
  selectedCount,
  onUpdateLine,
  onDeleteSelected,
  layers,
  activeLayerId,
  linetypes,
  onSetActiveLayer,
  onToggleLayerVisible,
  onToggleLayerLocked,
  onUpdateLayerStyle,
  onCreateLayer,
  onDeleteLayer,
  snapModes,
  onChangeSnapModes,
}) => {
  const [newLayerName, setNewLayerName] = useState('');
  const [newLayerColor, setNewLayerColor] = useState('#38bdf8');
  const [addingLayer, setAddingLayer] = useState(false);

  const isLoaded = lineTool?.state === 'LOADED';

  const commitCoord = (field: 'x1' | 'y1' | 'x2' | 'y2', raw: string) => {
    if (!selectedEntity) return;
    const val = parseFloat(raw);
    if (!Number.isNaN(val)) {
      onUpdateLine(selectedEntity.entity.id, { [field]: val });
    }
  };

  return (
    <aside className="right-inspector" aria-label="CAD Properties and Layers Inspector">
      {/* Compact Dynamic Tool Module Verification Block */}
      <div className="inspector-section">
        <div className="section-header">
          <span className="section-title" style={{ display: 'flex', alignItems: 'center', gap: 5 }}>
            <Cpu size={12} /> Dynamic Tool Module
          </span>
          <select
            className="cad-select"
            style={{ height: 22, fontSize: 10.5, padding: '0 4px' }}
            value={lineTool?.idleTimeoutSeconds || 30}
            onChange={(e) => onChangeTtl(Number(e.target.value))}
            title="Auto-unload idle timeout"
          >
            <option value={10}>TTL 10s</option>
            <option value={20}>TTL 20s</option>
            <option value={30}>TTL 30s</option>
            <option value={60}>TTL 60s</option>
            <option value={120}>TTL 2m</option>
          </select>
        </div>

        <div className="module-card">
          <div className="module-row">
            <div style={{ display: 'flex', alignItems: 'center', gap: 7 }}>
              <span className={`status-dot ${isLoaded ? 'loaded' : 'unloaded'}`} />
              <div>
                <div style={{ fontWeight: 600, fontSize: 12 }}>LINE Plugin</div>
                <div style={{ fontFamily: 'var(--font-mono)', fontSize: 10, color: 'var(--text-muted)' }}>
                  {isLoaded ? `${lineTool?.classLoaderTag || 'ToolCL'} · idle ${lineTool?.idleRemainingSeconds}s` : 'Unloaded (lazy)'}
                </div>
              </div>
            </div>
            {isLoaded ? (
              <button className="cad-btn outlined" style={{ height: 24, fontSize: 11 }} onClick={onUnloadTool}>
                Unload
              </button>
            ) : (
              <button className="cad-btn primary" style={{ height: 24, fontSize: 11 }} onClick={onLoadTool}>
                Load
              </button>
            )}
          </div>

          <div className="module-meta">
            <span>Loads: <strong>{lineTool?.loadCount ?? 0}</strong></span>
            <span>Unloads: <strong>{lineTool?.unloadCount ?? 0}</strong></span>
            <span>Runs: <strong>{lineTool?.executionCount ?? 0}</strong></span>
            <span>Last: <strong>{(lineTool?.lastLoadMs ?? 0).toFixed(1)}ms</strong></span>
          </div>
          {dirtyReport && dirtyReport.totalEntities > 0 && (
            <div style={{ marginTop: 6, paddingTop: 6, borderTop: '1px solid var(--border)', fontFamily: 'var(--font-mono)', fontSize: 10, color: 'var(--text-muted)' }}>
              Last dirty eval: <strong style={{ color: 'var(--accent)' }}>{dirtyReport.recalculatedEntities}/{dirtyReport.totalEntities}</strong> lines ({dirtyReport.dirtyChunksProcessed} chunk{dirtyReport.dirtyChunksProcessed === 1 ? '' : 's'})
            </div>
          )}
        </div>
      </div>

      {/* Temporary IndexedDB Chunk Cache */}
      <div className="inspector-section">
        <div className="section-header">
          <span className="section-title" style={{ display: 'flex', alignItems: 'center', gap: 5 }}>
            <Database size={12} /> Chunk Cache ({cacheStats.backend === 'indexeddb' ? 'IDB' : 'RAM'})
          </span>
          <select
            className="cad-select"
            style={{ height: 22, fontSize: 10.5, padding: '0 4px' }}
            value={idbTtlSeconds}
            onChange={(e) => onChangeIdbTtl(Number(e.target.value))}
            title="Temporary cache retention TTL"
          >
            <option value={30}>TTL 30s</option>
            <option value={120}>TTL 2m</option>
            <option value={300}>TTL 5m</option>
            <option value={600}>TTL 10m</option>
          </select>
        </div>

        <div className="module-card">
          <div className="module-row">
            <div style={{ display: 'flex', alignItems: 'center', gap: 7 }}>
              <span className={`status-dot ${idbCacheEnabled ? 'loaded' : 'unloaded'}`} />
              <div>
                <div style={{ fontWeight: 600, fontSize: 12 }}>
                  {idbCacheEnabled ? 'Caching Enabled' : 'Bypassed'}
                </div>
                <div style={{ fontFamily: 'var(--font-mono)', fontSize: 10, color: 'var(--text-muted)' }}>
                  {cacheStats.cachedChunks} chunk{cacheStats.cachedChunks === 1 ? '' : 's'} · {(cacheStats.approxBytes / 1024).toFixed(1)} KB
                </div>
              </div>
            </div>
            <div style={{ display: 'flex', gap: 4 }}>
              <button
                className={`cad-btn ${idbCacheEnabled ? 'active' : 'outlined'}`}
                style={{ height: 24, fontSize: 10.5, padding: '0 7px' }}
                onClick={onToggleIdbCache}
              >
                {idbCacheEnabled ? 'ON' : 'OFF'}
              </button>
              <button
                className="cad-btn outlined"
                style={{ height: 24, fontSize: 10.5, padding: '0 7px' }}
                onClick={onClearIdbCache}
                title="Clear temporary cached chunks from IndexedDB"
              >
                Clear
              </button>
            </div>
          </div>

          <div className="module-meta">
            <span>Hits: <strong>{cacheStats.hits}</strong></span>
            <span>Misses: <strong>{cacheStats.misses}</strong></span>
            <span>Epoch: <strong>{cacheStats.epoch ?? '-'}</strong></span>
          </div>
        </div>
      </div>

      {/* Pending / Failed Sync Queue (shown only when uncommitted lines exist) */}
      {pendingLines.length > 0 && (() => {
        const failedCount = pendingLines.filter((p) => p.status === 'failed').length;
        const retrying = pendingLines.filter((p) => p.status === 'retrying');
        const nextRetryMs = retrying.reduce<number | null>((min, p) => {
          if (p.nextRetryAt === null) return min;
          return min === null ? p.nextRetryAt : Math.min(min, p.nextRetryAt);
        }, null);
        const countdownSec = nextRetryMs !== null ? Math.max(0, Math.ceil((nextRetryMs - nowTick) / 1000)) : null;

        return (
          <div className="inspector-section">
            <div className="section-header">
              <span className="section-title" style={{ color: failedCount > 0 ? '#ef4444' : '#f59e0b' }}>
                Unsynced Lines ({pendingLines.length})
              </span>
            </div>
            <div className="module-card" style={{ borderColor: failedCount > 0 ? 'rgba(239,68,68,0.45)' : 'rgba(245,158,11,0.45)' }}>
              <div style={{ fontSize: 11, color: 'var(--text-secondary)', marginBottom: 6 }}>
                {failedCount > 0
                  ? `${failedCount} line(s) failed to save — kept on canvas.`
                  : countdownSec !== null
                    ? `Retrying in ${countdownSec}s...`
                    : 'Saving to server...'}
              </div>
              <div className="module-meta" style={{ marginBottom: failedCount > 0 ? 8 : 0 }}>
                <span>Pending: <strong>{pendingLines.filter((p) => p.status === 'pending').length}</strong></span>
                <span>Retrying: <strong>{retrying.length}</strong></span>
                <span style={{ color: failedCount > 0 ? '#ef4444' : undefined }}>Failed: <strong>{failedCount}</strong></span>
              </div>
              {failedCount > 0 && (
                <div style={{ display: 'flex', gap: 6 }}>
                  <button className="cad-btn primary" style={{ flex: 1, height: 24, fontSize: 11 }} onClick={onRetryFailedLines}>
                    Retry All
                  </button>
                  <button className="cad-btn danger" style={{ height: 24, fontSize: 11 }} onClick={onDiscardFailedLines}>
                    Discard
                  </button>
                </div>
              )}
            </div>
          </div>
        );
      })()}

      {/* Properties Panel (3b) */}
      <div className="inspector-section">
        <div className="section-header">
          <span className="section-title">Properties</span>
          {selectedCount > 0 && (
            <button className="cad-btn danger" style={{ height: 22, fontSize: 10.5, padding: '0 6px' }} onClick={onDeleteSelected}>
              <Trash2 size={11} /> Delete ({selectedCount})
            </button>
          )}
        </div>

        {selectedCount === 0 && (
          <p className="empty-hint">
            Select a line (or drag left→right for Window, right→left for Crossing) to inspect or edit coordinates, layer, and <code style={{ fontFamily: 'var(--font-mono)' }}>.lin</code> style.
          </p>
        )}

        {selectedCount > 1 && !selectedEntity && (
          <p className="empty-hint">
            <strong>{selectedCount}</strong> entities selected. Press <code>Delete</code> to remove or select a single line to edit coordinates.
          </p>
        )}

        {selectedEntity && (
          <div className="prop-grid">
            <span className="prop-label">ID</span>
            <span style={{ fontFamily: 'var(--font-mono)', fontSize: 10.5, color: 'var(--text-secondary)' }}>
              {selectedEntity.entity.id} ({selectedEntity.entity.source})
            </span>

            <span className="prop-label">X1 / Y1</span>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 4 }}>
              <input
                className="cad-input"
                key={`x1-${selectedEntity.entity.id}-${selectedEntity.entity.x1}`}
                defaultValue={selectedEntity.entity.x1.toFixed(2)}
                onBlur={(e) => commitCoord('x1', e.target.value)}
                onKeyDown={(e) => e.key === 'Enter' && commitCoord('x1', e.currentTarget.value)}
              />
              <input
                className="cad-input"
                key={`y1-${selectedEntity.entity.id}-${selectedEntity.entity.y1}`}
                defaultValue={selectedEntity.entity.y1.toFixed(2)}
                onBlur={(e) => commitCoord('y1', e.target.value)}
                onKeyDown={(e) => e.key === 'Enter' && commitCoord('y1', e.currentTarget.value)}
              />
            </div>

            <span className="prop-label">X2 / Y2</span>
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 4 }}>
              <input
                className="cad-input"
                key={`x2-${selectedEntity.entity.id}-${selectedEntity.entity.x2}`}
                defaultValue={selectedEntity.entity.x2.toFixed(2)}
                onBlur={(e) => commitCoord('x2', e.target.value)}
                onKeyDown={(e) => e.key === 'Enter' && commitCoord('x2', e.currentTarget.value)}
              />
              <input
                className="cad-input"
                key={`y2-${selectedEntity.entity.id}-${selectedEntity.entity.y2}`}
                defaultValue={selectedEntity.entity.y2.toFixed(2)}
                onBlur={(e) => commitCoord('y2', e.target.value)}
                onKeyDown={(e) => e.key === 'Enter' && commitCoord('y2', e.currentTarget.value)}
              />
            </div>

            <span className="prop-label">Length</span>
            <span style={{ fontFamily: 'var(--font-mono)', fontSize: 11.5 }}>
              {selectedEntity.length.toFixed(2)} <span style={{ color: 'var(--text-muted)' }}>∠ {selectedEntity.angleDeg.toFixed(1)}°</span>
            </span>

            <span className="prop-label">Layer</span>
            <select
              className="cad-select"
              style={{ height: 26, fontSize: 11.5 }}
              value={selectedEntity.entity.layerId}
              onChange={(e) => onUpdateLine(selectedEntity.entity.id, { layerId: e.target.value })}
            >
              {layers.map((l) => (
                <option key={l.id} value={l.id}>{l.name}</option>
              ))}
            </select>

            <span className="prop-label">Linetype</span>
            <select
              className="cad-select"
              style={{ height: 26, fontSize: 11.5 }}
              value={selectedEntity.entity.linetype || 'BYLAYER'}
              onChange={(e) => onUpdateLine(selectedEntity.entity.id, { linetype: e.target.value })}
            >
              <option value="BYLAYER">BYLAYER</option>
              {linetypes.map((lt) => (
                <option key={lt.name} value={lt.name}>{lt.name}</option>
              ))}
            </select>

            <span className="prop-label">Weight</span>
            <input
              className="cad-input"
              key={`lw-${selectedEntity.entity.id}-${selectedEntity.entity.lineweight}`}
              defaultValue={selectedEntity.entity.lineweight > 0 ? String(selectedEntity.entity.lineweight) : '1.2'}
              onBlur={(e) => {
                const v = parseFloat(e.target.value);
                if (!Number.isNaN(v)) onUpdateLine(selectedEntity.entity.id, { lineweight: v });
              }}
            />

            <span className="prop-label">Chunks</span>
            <span style={{ fontFamily: 'var(--font-mono)', fontSize: 10.5, color: 'var(--text-muted)' }}>
              {selectedEntity.chunks.join(', ')}
            </span>
          </div>
        )}
      </div>

      {/* Layers Panel (3b) */}
      <div className="inspector-section">
        <div className="section-header">
          <span className="section-title">Layers ({layers.length})</span>
          <button
            className="cad-btn icon-only"
            style={{ width: 22, height: 22 }}
            onClick={() => setAddingLayer((v) => !v)}
            title="New layer"
          >
            <Plus size={13} />
          </button>
        </div>

        {addingLayer && (
          <div style={{ display: 'flex', gap: 4, marginBottom: 8 }}>
            <input
              className="cad-input"
              placeholder="Layer name"
              value={newLayerName}
              onChange={(e) => setNewLayerName(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && newLayerName.trim()) {
                  onCreateLayer(newLayerName.trim(), newLayerColor, 'CONTINUOUS');
                  setNewLayerName('');
                  setAddingLayer(false);
                }
              }}
            />
            <select
              className="cad-select"
              style={{ height: 26, width: 46, padding: '0 2px', background: newLayerColor }}
              value={newLayerColor}
              onChange={(e) => setNewLayerColor(e.target.value)}
            >
              {LAYER_COLORS.map((c) => (
                <option key={c} value={c} style={{ background: c }}>{c}</option>
              ))}
            </select>
            <button
              className="cad-btn primary"
              style={{ height: 26, fontSize: 11, padding: '0 8px' }}
              onClick={() => {
                if (!newLayerName.trim()) return;
                onCreateLayer(newLayerName.trim(), newLayerColor, 'CONTINUOUS');
                setNewLayerName('');
                setAddingLayer(false);
              }}
            >
              Add
            </button>
          </div>
        )}

        <div className="layer-list">
          {layers.map((layer) => (
            <div
              key={layer.id}
              className={`layer-item ${activeLayerId === layer.id ? 'active' : ''}`}
              onClick={() => onSetActiveLayer(layer.id)}
            >
              <span
                className="color-swatch"
                style={{ background: layer.color }}
                title={`Color ${layer.color}`}
                onClick={(e) => {
                  e.stopPropagation();
                  const idx = LAYER_COLORS.indexOf(layer.color);
                  const next = LAYER_COLORS[(idx + 1) % LAYER_COLORS.length];
                  onUpdateLayerStyle(layer, { color: next });
                }}
              />
              <div style={{ minWidth: 0 }}>
                <div className="layer-name">{layer.name}</div>
              </div>
              <select
                className="cad-select"
                style={{ height: 20, fontSize: 9.5, padding: '0 3px', fontFamily: 'var(--font-mono)', width: 96 }}
                value={layer.linetype}
                onClick={(e) => e.stopPropagation()}
                onChange={(e) => onUpdateLayerStyle(layer, { linetype: e.target.value })}
              >
                {linetypes.map((lt) => (
                  <option key={lt.name} value={lt.name}>{lt.name}</option>
                ))}
              </select>
              <button
                className="cad-btn icon-only"
                style={{ width: 20, height: 20 }}
                onClick={(e) => {
                  e.stopPropagation();
                  onToggleLayerVisible(layer);
                }}
                title={layer.visible ? 'Hide layer' : 'Show layer'}
              >
                {layer.visible ? <Eye size={12} /> : <EyeOff size={12} style={{ opacity: 0.45 }} />}
              </button>
              <button
                className="cad-btn icon-only"
                style={{ width: 20, height: 20 }}
                onClick={(e) => {
                  e.stopPropagation();
                  onToggleLayerLocked(layer);
                }}
                title={layer.locked ? 'Unlock layer' : 'Lock layer'}
              >
                {layer.locked ? <Lock size={11} color="#f59e0b" /> : <Unlock size={11} style={{ opacity: 0.4 }} />}
              </button>
              {layer.id !== '0' && layers.length > 1 && (
                <button
                  className="cad-btn icon-only"
                  style={{ width: 16, height: 18, display: 'none' }}
                  onClick={(e) => {
                    e.stopPropagation();
                    onDeleteLayer(layer.id);
                  }}
                >
                  <Trash2 size={10} />
                </button>
              )}
            </div>
          ))}
        </div>
      </div>

      {/* OSNAP Precision Toggles */}
      <div className="inspector-section" style={{ borderBottom: 'none' }}>
        <div className="section-header">
          <span className="section-title">OSNAP Modes</span>
          <button
            className={`snap-chip ${snapModes.enabled ? 'on' : ''}`}
            onClick={() => onChangeSnapModes({ ...snapModes, enabled: !snapModes.enabled })}
          >
            {snapModes.enabled ? 'ON (F3)' : 'OFF (F3)'}
          </button>
        </div>
        <div className="snap-chips">
          {(
            [
              ['endpoint', 'END'],
              ['midpoint', 'MID'],
              ['intersection', 'INT'],
              ['perpendicular', 'PERP'],
              ['nearest', 'NEAR'],
              ['point', 'PT'],
              ['grid', 'GRID'],
            ] as const
          ).map(([key, label]) => (
            <button
              key={key}
              className={`snap-chip ${snapModes[key] ? 'on' : ''}`}
              disabled={!snapModes.enabled}
              onClick={() => onChangeSnapModes({ ...snapModes, [key]: !snapModes[key] })}
            >
              {label}
            </button>
          ))}
        </div>
      </div>
    </aside>
  );
};
