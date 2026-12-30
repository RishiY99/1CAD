import React, { useEffect, useRef, useState } from 'react';
import type { ProjectionTelemetry, SnapModes, ToolDescriptor } from '../types';

interface CommandBarProps {
  history: string[];
  promptLabel: string;
  onSubmitCommand: (cmd: string) => void;
  cursorWorld: { x: number; y: number };
  ortho: boolean;
  showGrid: boolean;
  showChunks: boolean;
  snapModes: SnapModes;
  annotationScale: number;
  telemetry: ProjectionTelemetry | null;
  lineTool: ToolDescriptor | null;
  onToggleOrtho: () => void;
  onToggleGrid: () => void;
  onToggleChunks: () => void;
  onToggleOsnap: () => void;
}

export const CommandBar: React.FC<CommandBarProps> = ({
  history,
  promptLabel,
  onSubmitCommand,
  cursorWorld,
  ortho,
  showGrid,
  showChunks,
  snapModes,
  annotationScale,
  telemetry,
  lineTool,
  onToggleOrtho,
  onToggleGrid,
  onToggleChunks,
  onToggleOsnap,
}) => {
  const [value, setValue] = useState('');
  const histRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (histRef.current) {
      histRef.current.scrollTop = histRef.current.scrollHeight;
    }
  }, [history]);

  const handleSubmit = (e: React.FormEvent) => {
    e.preventDefault();
    const trimmed = value.trim();
    if (!trimmed) return;
    onSubmitCommand(trimmed);
    setValue('');
  };

  return (
    <footer className="cad-footer">
      <div className="cli-history" ref={histRef}>
        {history.slice(-4).map((line, i) => (
          <div className="cli-line" key={`${i}-${line.slice(0, 12)}`}>
            {line}
          </div>
        ))}
      </div>

      <form className="cli-input-row" onSubmit={handleSubmit}>
        <span className="cli-prompt">{promptLabel}</span>
        <input
          id="cad-cli-input"
          className="cli-input"
          value={value}
          onChange={(e) => setValue(e.target.value)}
          placeholder="Type command (LINE, UNDO, REDO, ZOOM E, STRESS 25000, LOAD, UNLOAD, HELP) or coords (x,y / @dx,dy / @len<deg)"
          autoComplete="off"
          spellCheck={false}
        />
      </form>

      <div className="status-bar">
        <div className="status-cluster">
          <span className="status-metric" style={{ minWidth: 145 }}>
            XY: <strong>{cursorWorld.x.toFixed(1)}, {cursorWorld.y.toFixed(1)}</strong>
          </span>
          <button className={`status-toggle ${showGrid ? 'on' : ''}`} onClick={onToggleGrid}>GRID</button>
          <button className={`status-toggle ${ortho ? 'on' : ''}`} onClick={onToggleOrtho}>ORTHO (F8)</button>
          <button className={`status-toggle ${snapModes.enabled ? 'on' : ''}`} onClick={onToggleOsnap}>OSNAP (F3)</button>
          <button className={`status-toggle ${showChunks ? 'on' : ''}`} onClick={onToggleChunks}>CHUNKS</button>
          <span className="status-metric">Scale <strong>1:{annotationScale}</strong></span>
        </div>

        <div className="status-cluster">
          {telemetry && (
            <>
              <span className="status-metric" title="Visible spatial chunks / total populated chunks">
                Chunks <strong>{telemetry.visibleChunks}/{telemetry.totalChunks}</strong>
              </span>
              <span className="status-metric" title="Projected lines rendered / total lines in drawing">
                Lines <strong>{telemetry.projectedLines}/{telemetry.totalLines}</strong>
              </span>
              <span className="status-metric" title="Backend Java projection or local IDB projection latency">
                Proj <strong>{telemetry.projectionMs.toFixed(1)}ms</strong>
              </span>
              {telemetry.idbCached !== undefined && (
                <span className="status-metric" title="IndexedDB temporary chunk cache (hits / misses / cached chunks)">
                  IDB <strong>{telemetry.idbHits ?? 0}H/{telemetry.idbMisses ?? 0}M ({telemetry.idbCached})</strong>
                </span>
              )}
              {telemetry.overviewMode && (
                <span className="status-metric" style={{ color: '#fbbf24' }} title="Zoomed-out server summary overview tiles active">
                  LOD <strong>OVERVIEW</strong>
                </span>
              )}
            </>
          )}
          <span className="status-metric" style={{ display: 'inline-flex', alignItems: 'center', gap: 5 }}>
            <span className={`status-dot ${lineTool?.state === 'LOADED' ? 'loaded' : 'unloaded'}`} />
            LINE <strong>{lineTool?.state === 'LOADED' ? 'LOADED' : 'UNLOADED'}</strong>
          </span>
        </div>
      </div>
    </footer>
  );
};
