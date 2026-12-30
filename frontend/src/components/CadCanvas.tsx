import React, { useEffect, useRef } from 'react';
import type {
  ActiveMode,
  CameraState,
  OverviewResponse,
  PendingLine,
  ProjectionResponse,
  SnapResult,
} from '../types';

interface CadCanvasProps {
  projection: ProjectionResponse | null;
  overview: OverviewResponse | null;
  pendingLines: PendingLine[];
  camera: CameraState;
  mode: ActiveMode;
  showGrid: boolean;
  showChunks: boolean;
  ortho: boolean;
  selectedIds: Set<string>;
  lineAnchor: { x: number; y: number } | null;
  dimAnchor: { x: number; y: number } | null;
  cursorWorld: { x: number; y: number };
  snap: SnapResult | null;
  dragBox: { sx1: number; sy1: number; sx2: number; sy2: number } | null;
  onResize: (w: number, h: number) => void;
  onPointerMove: (sx: number, sy: number, wx: number, wy: number, buttons: number) => void;
  onPointerDown: (sx: number, sy: number, wx: number, wy: number, button: number, shiftKey: boolean) => void;
  onPointerUp: (sx: number, sy: number, wx: number, wy: number, button: number) => void;
  onWheel: (sx: number, sy: number, deltaY: number) => void;
  onDoubleClick: () => void;
  onContextMenu: (e: React.MouseEvent) => void;
}

export const CadCanvas: React.FC<CadCanvasProps> = ({
  projection,
  overview,
  pendingLines,
  camera,
  mode,
  showGrid,
  showChunks,
  ortho,
  selectedIds,
  lineAnchor,
  dimAnchor,
  cursorWorld,
  snap,
  dragBox,
  onResize,
  onPointerMove,
  onPointerDown,
  onPointerUp,
  onWheel,
  onDoubleClick,
  onContextMenu,
}) => {
  const containerRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const sizeRef = useRef({ w: 800, h: 600 });

  useEffect(() => {
    const el = containerRef.current;
    if (!el) return;
    const obs = new ResizeObserver((entries) => {
      for (const entry of entries) {
        const w = Math.max(200, Math.floor(entry.contentRect.width));
        const h = Math.max(200, Math.floor(entry.contentRect.height));
        sizeRef.current = { w, h };
        onResize(w, h);
      }
    });
    obs.observe(el);
    return () => obs.disconnect();
  }, [onResize]);

  const worldToScreen = (wx: number, wy: number, w: number, h: number) => ({
    sx: w * 0.5 + (wx - camera.centerX) * camera.zoom,
    sy: h * 0.5 - (wy - camera.centerY) * camera.zoom,
  });

  const screenToWorld = (sx: number, sy: number, w: number, h: number) => ({
    wx: camera.centerX + (sx - w * 0.5) / camera.zoom,
    wy: camera.centerY - (sy - h * 0.5) / camera.zoom,
  });

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const { w, h } = sizeRef.current;
    const dpr = window.devicePixelRatio || 1;
    if (canvas.width !== Math.floor(w * dpr) || canvas.height !== Math.floor(h * dpr)) {
      canvas.width = Math.floor(w * dpr);
      canvas.height = Math.floor(h * dpr);
    }

    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    // 1. Background drafting slate
    ctx.fillStyle = '#0f1317';
    ctx.fillRect(0, 0, w, h);

    // 2. Adaptive CAD drafting grid
    if (showGrid) {
      let step = 10;
      while (step * camera.zoom < 18) step *= 5;
      while (step * camera.zoom > 120) step /= 2;
      const majorStep = step * 5;

      const minW = screenToWorld(0, h, w, h);
      const maxW = screenToWorld(w, 0, w, h);
      const startX = Math.floor(minW.wx / step) * step;
      const startY = Math.floor(minW.wy / step) * step;

      ctx.lineWidth = 1;
      for (let x = startX; x <= maxW.wx; x += step) {
        const sx = Math.round(worldToScreen(x, 0, w, h).sx) + 0.5;
        const isMajor = Math.abs(Math.round(x / majorStep) * majorStep - x) < 1e-4;
        ctx.strokeStyle = isMajor ? 'rgba(148, 163, 184, 0.13)' : 'rgba(148, 163, 184, 0.05)';
        ctx.beginPath();
        ctx.moveTo(sx, 0);
        ctx.lineTo(sx, h);
        ctx.stroke();
      }
      for (let y = startY; y <= maxW.wy; y += step) {
        const sy = Math.round(worldToScreen(0, y, w, h).sy) + 0.5;
        const isMajor = Math.abs(Math.round(y / majorStep) * majorStep - y) < 1e-4;
        ctx.strokeStyle = isMajor ? 'rgba(148, 163, 184, 0.13)' : 'rgba(148, 163, 184, 0.05)';
        ctx.beginPath();
        ctx.moveTo(0, sy);
        ctx.lineTo(w, sy);
        ctx.stroke();
      }

      // Origin axes
      const orig = worldToScreen(0, 0, w, h);
      if (orig.sx >= 0 && orig.sx <= w) {
        ctx.strokeStyle = 'rgba(34, 197, 94, 0.35)';
        ctx.beginPath();
        ctx.moveTo(orig.sx, 0);
        ctx.lineTo(orig.sx, h);
        ctx.stroke();
      }
      if (orig.sy >= 0 && orig.sy <= h) {
        ctx.strokeStyle = 'rgba(239, 68, 68, 0.35)';
        ctx.beginPath();
        ctx.moveTo(0, orig.sy);
        ctx.lineTo(w, orig.sy);
        ctx.stroke();
      }
    }

    // 3. Optional Spatial Chunk Overlay (visual proof of partial chunk loading!)
    if (showChunks && projection?.chunks) {
      ctx.save();
      ctx.font = '600 10px "IBM Plex Mono", monospace';
      for (const ch of projection.chunks) {
        ctx.fillStyle = 'rgba(56, 189, 248, 0.055)';
        ctx.fillRect(ch.sx, ch.sy, ch.w, ch.h);
        ctx.strokeStyle = 'rgba(56, 189, 248, 0.42)';
        ctx.setLineDash([5, 4]);
        ctx.lineWidth = 1.1;
        ctx.strokeRect(ch.sx, ch.sy, ch.w, ch.h);
        ctx.setLineDash([]);
        if (ch.w > 64 && ch.h > 36) {
          const lbl = `chunk ${ch.key}`;
          const tw = ctx.measureText(lbl).width;
          ctx.fillStyle = 'rgba(15, 19, 23, 0.85)';
          ctx.fillRect(ch.sx + 5, ch.sy + 5, tw + 8, 15);
          ctx.fillStyle = '#7dd3fc';
          ctx.fillText(lbl, ch.sx + 9, ch.sy + 16);
        }
      }
      ctx.restore();
    }

    // 4. Server-rendered Overview Density Tiles (Option 4: zoomed-out LOD) OR Full Projected Lines
    if (overview && overview.tiles.length > 0) {
      ctx.save();
      const grid = Math.max(1, overview.gridResolution || 10);
      let maxBinCount = 1;
      for (const tile of overview.tiles) {
        for (const bin of tile.bins) {
          if (bin[2] > maxBinCount) maxBinCount = bin[2];
        }
      }

      for (const tile of overview.tiles) {
        const cs = tile.maxX - tile.minX;
        const cellWorld = cs / grid;
        const cellW = Math.max(1, cellWorld * camera.zoom);
        const cellH = Math.max(1, cellWorld * camera.zoom);

        // Density bins (no flickering as zoom changes)
        for (const [gx, gy, count] of tile.bins) {
          const intensity = Math.min(1, Math.log1p(count) / Math.log1p(maxBinCount));
          const wx = tile.minX + gx * cellWorld;
          const wy = tile.minY + (gy + 1) * cellWorld;
          const p = worldToScreen(wx, wy, w, h);
          ctx.fillStyle = tile.color || '#38bdf8';
          ctx.globalAlpha = 0.14 + intensity * 0.56;
          ctx.fillRect(p.sx, p.sy, cellW + 0.5, cellH + 0.5);
        }

        // Major skeleton lines stay crisp on top of density cells
        ctx.globalAlpha = 0.85;
        ctx.strokeStyle = tile.color || '#e2e8f0';
        ctx.lineWidth = 1.1;
        ctx.beginPath();
        for (const [x1, y1, x2, y2] of tile.majorLines) {
          const p1 = worldToScreen(x1, y1, w, h);
          const p2 = worldToScreen(x2, y2, w, h);
          ctx.moveTo(p1.sx, p1.sy);
          ctx.lineTo(p2.sx, p2.sy);
        }
        ctx.stroke();

        // Optional chunk bounds in overview mode
        if (showChunks) {
          const tl = worldToScreen(tile.minX, tile.maxY, w, h);
          ctx.globalAlpha = 1;
          ctx.strokeStyle = 'rgba(56, 189, 248, 0.35)';
          ctx.setLineDash([4, 3]);
          ctx.lineWidth = 1;
          ctx.strokeRect(tl.sx, tl.sy, cs * camera.zoom, cs * camera.zoom);
          ctx.setLineDash([]);
        }
      }
      ctx.restore();
    } else if (projection?.lines) {
      ctx.save();
      ctx.lineCap = 'round';
      for (const l of projection.lines) {
        const isSel = selectedIds.has(l.id);
        ctx.beginPath();
        ctx.strokeStyle = isSel ? '#38bdf8' : l.color;
        ctx.lineWidth = isSel ? Math.max(2.6, l.lineweight + 1.2) : Math.max(1.0, l.lineweight);
        ctx.setLineDash(l.dash && l.dash.length > 0 ? l.dash : []);
        ctx.moveTo(l.sx1, l.sy1);
        ctx.lineTo(l.sx2, l.sy2);
        ctx.stroke();

        // Selection grips at endpoints & midpoint
        if (isSel) {
          ctx.setLineDash([]);
          ctx.fillStyle = '#0f1317';
          ctx.strokeStyle = '#38bdf8';
          ctx.lineWidth = 1.5;
          const pts = [
            [l.sx1, l.sy1],
            [l.sx2, l.sy2],
            [(l.sx1 + l.sx2) * 0.5, (l.sy1 + l.sy2) * 0.5],
          ];
          for (const [gx, gy] of pts) {
            ctx.fillRect(gx - 3.5, gy - 3.5, 7, 7);
            ctx.strokeRect(gx - 3.5, gy - 3.5, 7, 7);
          }
        }
      }
      ctx.restore();
    }

    // 4b. Optimistic pending / retrying / failed lines (always kept visible on canvas!)
    if (pendingLines.length > 0) {
      ctx.save();
      ctx.lineCap = 'round';
      for (const pl of pendingLines) {
        const p1 = worldToScreen(pl.x1, pl.y1, w, h);
        const p2 = worldToScreen(pl.x2, pl.y2, w, h);
        const stroke =
          pl.status === 'failed'
            ? '#ef4444'
            : pl.status === 'retrying'
              ? '#f59e0b'
              : pl.color || '#38bdf8';
        ctx.strokeStyle = stroke;
        ctx.lineWidth = pl.status === 'failed' ? 2.4 : 1.8;
        ctx.setLineDash(pl.status === 'failed' ? [6, 3] : [5, 4]);
        ctx.globalAlpha = pl.status === 'pending' ? 0.85 : 0.95;
        ctx.beginPath();
        ctx.moveTo(p1.sx, p1.sy);
        ctx.lineTo(p2.sx, p2.sy);
        ctx.stroke();

        // Small status dot at midpoint for failed/retrying lines
        if (pl.status === 'failed' || pl.status === 'retrying') {
          ctx.setLineDash([]);
          const mx = (p1.sx + p2.sx) * 0.5;
          const my = (p1.sy + p2.sy) * 0.5;
          ctx.fillStyle = stroke;
          ctx.beginPath();
          ctx.arc(mx, my, 3.5, 0, Math.PI * 2);
          ctx.fill();
        }
      }
      ctx.restore();
    }

    // 5. Imported Points (.csv/.xyz/.txt or DXF POINT)
    if (projection?.points) {
      ctx.save();
      ctx.font = '10px "IBM Plex Mono", monospace';
      for (const p of projection.points) {
        ctx.strokeStyle = p.color;
        ctx.lineWidth = 1.4;
        ctx.beginPath();
        ctx.arc(p.sx, p.sy, 3.5, 0, Math.PI * 2);
        ctx.moveTo(p.sx - 6, p.sy);
        ctx.lineTo(p.sx + 6, p.sy);
        ctx.moveTo(p.sx, p.sy - 6);
        ctx.lineTo(p.sx, p.sy + 6);
        ctx.stroke();
        if (p.label) {
          ctx.fillStyle = p.color;
          ctx.fillText(`${p.label}`, p.sx + 8, p.sy - 4);
        }
      }
      ctx.restore();
    }

    // 6. Scale-aware Annotations (TEXT & LINEAR DIMENSION)
    if (projection?.annotations) {
      ctx.save();
      for (const a of projection.annotations) {
        ctx.strokeStyle = a.color;
        ctx.fillStyle = a.color;
        const fs = Math.max(8, Math.min(72, a.fontSizePx));
        ctx.font = `600 ${fs.toFixed(1)}px "IBM Plex Mono", monospace`;

        if (a.kind === 'DIMENSION') {
          const dx = a.sx2 - a.sx1;
          const dy = a.sy2 - a.sy1;
          const len = Math.hypot(dx, dy);
          if (len > 4) {
            const nx = -dy / len;
            const ny = dx / len;
            // Screen Y is flipped relative to world Y
            const ox1 = a.sx1 + nx * (-a.offsetPx);
            const oy1 = a.sy1 + ny * (-a.offsetPx);
            const ox2 = a.sx2 + nx * (-a.offsetPx);
            const oy2 = a.sy2 + ny * (-a.offsetPx);

            ctx.lineWidth = 1;
            ctx.beginPath();
            // Extension lines
            ctx.moveTo(a.sx1, a.sy1);
            ctx.lineTo(ox1, oy1);
            ctx.moveTo(a.sx2, a.sy2);
            ctx.lineTo(ox2, oy2);
            // Dimension line
            ctx.moveTo(ox1, oy1);
            ctx.lineTo(ox2, oy2);
            ctx.stroke();

            // Tick marks
            const ux = dx / len;
            const uy = dy / len;
            const tick = 4.5;
            ctx.beginPath();
            ctx.moveTo(ox1 - (ux + nx) * tick * 0.5, oy1 - (uy + ny) * tick * 0.5);
            ctx.lineTo(ox1 + (ux + nx) * tick * 0.5, oy1 + (uy + ny) * tick * 0.5);
            ctx.moveTo(ox2 - (ux + nx) * tick * 0.5, oy2 - (uy + ny) * tick * 0.5);
            ctx.lineTo(ox2 + (ux + nx) * tick * 0.5, oy2 + (uy + ny) * tick * 0.5);
            ctx.stroke();

            const mx = (ox1 + ox2) * 0.5;
            const my = (oy1 + oy2) * 0.5;
            const tw = ctx.measureText(a.text).width;
            ctx.fillStyle = '#0f1317';
            ctx.fillRect(mx - tw * 0.5 - 3, my - fs * 0.6 - 1, tw + 6, fs + 2);
            ctx.fillStyle = a.color;
            ctx.textAlign = 'center';
            ctx.textBaseline = 'middle';
            ctx.fillText(a.text, mx, my);
            ctx.textAlign = 'left';
            ctx.textBaseline = 'alphabetic';
          }
        } else {
          ctx.textAlign = 'left';
          ctx.textBaseline = 'middle';
          ctx.fillText(a.text, a.sx1, a.sy1);
        }
      }
      ctx.restore();
    }

    // 7. Active optimistic rubber-band preview (LINE or DIMENSION)
    const activeTarget = snap?.snapped ? { x: snap.x, y: snap.y } : cursorWorld;
    if (mode === 'line' && lineAnchor) {
      let tx = activeTarget.x;
      let ty = activeTarget.y;
      if (ortho) {
        if (Math.abs(tx - lineAnchor.x) >= Math.abs(ty - lineAnchor.y)) ty = lineAnchor.y;
        else tx = lineAnchor.x;
      }
      const p1 = worldToScreen(lineAnchor.x, lineAnchor.y, w, h);
      const p2 = worldToScreen(tx, ty, w, h);

      ctx.save();
      ctx.strokeStyle = '#38bdf8';
      ctx.lineWidth = 1.6;
      ctx.setLineDash([5, 4]);
      ctx.beginPath();
      ctx.moveTo(p1.sx, p1.sy);
      ctx.lineTo(p2.sx, p2.sy);
      ctx.stroke();
      ctx.setLineDash([]);

      // Live dynamic dimension pill near midpoint
      const len = Math.hypot(tx - lineAnchor.x, ty - lineAnchor.y);
      let ang = (Math.atan2(ty - lineAnchor.y, tx - lineAnchor.x) * 180) / Math.PI;
      if (ang < 0) ang += 360;
      const label = `${len.toFixed(2)}  ∠${ang.toFixed(1)}°`;
      ctx.font = '600 11px "IBM Plex Mono", monospace';
      const tw = ctx.measureText(label).width;
      const mx = (p1.sx + p2.sx) * 0.5;
      const my = (p1.sy + p2.sy) * 0.5 - 16;
      ctx.fillStyle = 'rgba(15, 19, 23, 0.92)';
      ctx.strokeStyle = 'rgba(56, 189, 248, 0.6)';
      ctx.lineWidth = 1;
      ctx.fillRect(mx - tw * 0.5 - 6, my - 9, tw + 12, 18);
      ctx.strokeRect(mx - tw * 0.5 - 6, my - 9, tw + 12, 18);
      ctx.fillStyle = '#e6edf3';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      ctx.fillText(label, mx, my);
      ctx.restore();
    }

    if (mode === 'dimension' && dimAnchor) {
      const p1 = worldToScreen(dimAnchor.x, dimAnchor.y, w, h);
      const p2 = worldToScreen(activeTarget.x, activeTarget.y, w, h);
      const dist = Math.hypot(activeTarget.x - dimAnchor.x, activeTarget.y - dimAnchor.y);
      ctx.save();
      ctx.strokeStyle = '#fbbf24';
      ctx.lineWidth = 1.3;
      ctx.setLineDash([4, 3]);
      ctx.beginPath();
      ctx.moveTo(p1.sx, p1.sy);
      ctx.lineTo(p2.sx, p2.sy);
      ctx.stroke();
      ctx.setLineDash([]);
      ctx.font = '600 11px "IBM Plex Mono", monospace';
      ctx.fillStyle = '#fbbf24';
      ctx.fillText(`DIM ${dist.toFixed(2)}`, (p1.sx + p2.sx) * 0.5 + 8, (p1.sy + p2.sy) * 0.5 - 8);
      ctx.restore();
    }

    // 8. Window / Crossing selection rectangle
    if (dragBox) {
      const x = Math.min(dragBox.sx1, dragBox.sx2);
      const y = Math.min(dragBox.sy1, dragBox.sy2);
      const bw = Math.abs(dragBox.sx2 - dragBox.sx1);
      const bh = Math.abs(dragBox.sy2 - dragBox.sy1);
      const crossing = dragBox.sx2 < dragBox.sx1;
      ctx.save();
      ctx.fillStyle = crossing ? 'rgba(34, 197, 94, 0.12)' : 'rgba(56, 189, 248, 0.12)';
      ctx.strokeStyle = crossing ? '#22c55e' : '#38bdf8';
      ctx.lineWidth = 1.2;
      ctx.setLineDash(crossing ? [5, 4] : []);
      ctx.fillRect(x, y, bw, bh);
      ctx.strokeRect(x, y, bw, bh);
      ctx.restore();
    }

    // 9. OSNAP marker glyph
    if (snap?.snapped && snap.type !== 'NONE') {
      const sp = worldToScreen(snap.x, snap.y, w, h);
      const sz = 6;
      ctx.save();
      ctx.strokeStyle = snap.type === 'GRID' ? '#94a3b8' : '#22c55e';
      ctx.fillStyle = snap.type === 'GRID' ? '#94a3b8' : '#22c55e';
      ctx.lineWidth = 1.8;

      switch (snap.type) {
        case 'ENDPOINT':
          ctx.strokeRect(sp.sx - sz, sp.sy - sz, sz * 2, sz * 2);
          break;
        case 'MIDPOINT':
          ctx.beginPath();
          ctx.moveTo(sp.sx, sp.sy - sz - 1);
          ctx.lineTo(sp.sx + sz + 1, sp.sy + sz);
          ctx.lineTo(sp.sx - sz - 1, sp.sy + sz);
          ctx.closePath();
          ctx.stroke();
          break;
        case 'INTERSECTION':
          ctx.beginPath();
          ctx.moveTo(sp.sx - sz, sp.sy - sz);
          ctx.lineTo(sp.sx + sz, sp.sy + sz);
          ctx.moveTo(sp.sx + sz, sp.sy - sz);
          ctx.lineTo(sp.sx - sz, sp.sy + sz);
          ctx.stroke();
          break;
        case 'PERPENDICULAR':
          ctx.beginPath();
          ctx.moveTo(sp.sx - sz, sp.sy + sz);
          ctx.lineTo(sp.sx - sz, sp.sy - sz);
          ctx.lineTo(sp.sx + sz, sp.sy - sz);
          ctx.moveTo(sp.sx - sz, sp.sy);
          ctx.lineTo(sp.sx, sp.sy);
          ctx.lineTo(sp.sx, sp.sy - sz);
          ctx.stroke();
          break;
        case 'POINT':
          ctx.beginPath();
          ctx.arc(sp.sx, sp.sy, sz, 0, Math.PI * 2);
          ctx.stroke();
          break;
        case 'NEAREST':
          ctx.beginPath();
          ctx.moveTo(sp.sx - sz, sp.sy - sz);
          ctx.lineTo(sp.sx + sz, sp.sy - sz);
          ctx.lineTo(sp.sx - sz, sp.sy + sz);
          ctx.lineTo(sp.sx + sz, sp.sy + sz);
          ctx.closePath();
          ctx.stroke();
          break;
        default:
          ctx.beginPath();
          ctx.moveTo(sp.sx - 4, sp.sy);
          ctx.lineTo(sp.sx + 4, sp.sy);
          ctx.moveTo(sp.sx, sp.sy - 4);
          ctx.lineTo(sp.sx, sp.sy + 4);
          ctx.stroke();
      }

      ctx.font = '600 9.5px "IBM Plex Mono", monospace';
      ctx.fillText(snap.type, sp.sx + 10, sp.sy - 8);
      ctx.restore();
    }
  }, [projection, overview, pendingLines, camera, mode, showGrid, showChunks, ortho, selectedIds, lineAnchor, dimAnchor, cursorWorld, snap, dragBox]);

  const handleMouse = (
    e: React.MouseEvent<HTMLCanvasElement>,
    cb: (sx: number, sy: number, wx: number, wy: number) => void
  ) => {
    const rect = e.currentTarget.getBoundingClientRect();
    const sx = e.clientX - rect.left;
    const sy = e.clientY - rect.top;
    const { w, h } = sizeRef.current;
    const { wx, wy } = screenToWorld(sx, sy, w, h);
    cb(sx, sy, wx, wy);
  };

  const cursorStyle = mode === 'pan' ? 'grab' : mode === 'select' ? 'default' : 'crosshair';

  return (
    <div ref={containerRef} className="canvas-stage">
      <canvas
        ref={canvasRef}
        style={{ cursor: cursorStyle }}
        onMouseMove={(e) =>
          handleMouse(e, (sx, sy, wx, wy) => onPointerMove(sx, sy, wx, wy, e.buttons))
        }
        onMouseDown={(e) =>
          handleMouse(e, (sx, sy, wx, wy) => onPointerDown(sx, sy, wx, wy, e.button, e.shiftKey))
        }
        onMouseUp={(e) =>
          handleMouse(e, (sx, sy, wx, wy) => onPointerUp(sx, sy, wx, wy, e.button))
        }
        onWheel={(e) => {
          e.preventDefault();
          const rect = e.currentTarget.getBoundingClientRect();
          onWheel(e.clientX - rect.left, e.clientY - rect.top, e.deltaY);
        }}
        onDoubleClick={onDoubleClick}
        onContextMenu={onContextMenu}
      />
    </div>
  );
};
