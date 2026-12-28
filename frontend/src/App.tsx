import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Compass,
  FolderOpen,
  Grid3x3,
  Hand,
  Maximize2,
  Minus,
  MousePointer2,
  Redo2,
  Ruler,
  Sparkles,
  Type,
  Undo2,
  Zap,
} from 'lucide-react';
import { api } from './api';
import type {
  ActiveMode,
  BoundingBox,
  CameraState,
  DirtyReport,
  HistoryState,
  Layer,
  LineEntity,
  LineType,
  ProjectionResponse,
  SketchDetectionResult,
  SnapModes,
  SnapResult,
  ToolDescriptor,
} from './types';
import { CadCanvas } from './components/CadCanvas';
import { RightInspector } from './components/RightInspector';
import { CommandBar } from './components/CommandBar';
import { SketchModal } from './components/SketchModal';
import { FileIoModal } from './components/FileIoModal';

const DEFAULT_SNAPS: SnapModes = {
  enabled: true,
  endpoint: true,
  midpoint: true,
  intersection: true,
  perpendicular: true,
  nearest: true,
  point: true,
  grid: false,
  gridSize: 10,
};

export function App() {
  const [mode, setMode] = useState<ActiveMode>('select');
  const [camera, setCamera] = useState<CameraState>({ centerX: 120, centerY: 80, zoom: 2.7 });
  const [viewportSize, setViewportSize] = useState({ w: 900, h: 600 });
  const [projection, setProjection] = useState<ProjectionResponse | null>(null);

  const [layers, setLayers] = useState<Layer[]>([]);
  const [activeLayerId, setActiveLayerId] = useState('WALLS');
  const [linetypes, setLinetypes] = useState<LineType[]>([]);
  const [lineTool, setLineTool] = useState<ToolDescriptor | null>(null);
  const [historyState, setHistoryState] = useState<HistoryState>({
    canUndo: false, canRedo: false, undoDepth: 0, redoDepth: 0, lastAction: null,
  });
  const [dirtyReport, setDirtyReport] = useState<DirtyReport | null>(null);

  const [showGrid, setShowGrid] = useState(true);
  const [showChunks, setShowChunks] = useState(false);
  const [ortho, setOrtho] = useState(false);
  const [annotationScale, setAnnotationScale] = useState(1);
  const [snapModes, setSnapModes] = useState<SnapModes>(DEFAULT_SNAPS);

  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [selectedDetail, setSelectedDetail] = useState<{
    entity: LineEntity; length: number; angleDeg: number; chunks: string[];
  } | null>(null);

  const [lineAnchor, setLineAnchor] = useState<{ x: number; y: number } | null>(null);
  const [dimAnchor, setDimAnchor] = useState<{ x: number; y: number } | null>(null);
  const [cursorWorld, setCursorWorld] = useState({ x: 0, y: 0 });
  const [snap, setSnap] = useState<SnapResult | null>(null);
  const [dragBox, setDragBox] = useState<{ sx1: number; sy1: number; sx2: number; sy2: number } | null>(null);

  const [cliHistory, setCliHistory] = useState<string[]>([
    'DraftCore CAD (Java 21) ready. Dynamic LINE plugin starts UNLOADED until first draw/load.',
  ]);
  const [toast, setToast] = useState<{ text: string; error?: boolean } | null>(null);
  const [showStressMenu, setShowStressMenu] = useState(false);
  const [showSketchModal, setShowSketchModal] = useState(false);
  const [fileModalTab, setFileModalTab] = useState<'dxf' | 'lin' | 'points' | null>(null);

  const panRef = useRef<{ active: boolean; sx: number; sy: number; cx: number; cy: number }>({
    active: false, sx: 0, sy: 0, cx: 0, cy: 0,
  });
  const dragBoxRef = useRef<{ sx1: number; sy1: number; wx1: number; wy1: number; sx2: number; sy2: number; wx2: number; wy2: number } | null>(null);
  const projReqIdRef = useRef(0);
  const osnapTimerRef = useRef<number | null>(null);
  const spaceDownRef = useRef(false);

  const logCli = useCallback((msg: string) => {
    setCliHistory((prev) => [...prev.slice(-40), msg]);
  }, []);

  const flashToast = useCallback((text: string, error = false) => {
    setToast({ text, error });
    window.setTimeout(() => setToast((cur) => (cur?.text === text ? null : cur)), 2800);
  }, []);

  const fitExtents = useCallback((ext: BoundingBox, size = viewportSize) => {
    const bw = Math.max(20, ext.maxX - ext.minX);
    const bh = Math.max(20, ext.maxY - ext.minY);
    const zoom = Math.max(0.03, Math.min(25, Math.min((size.w * 0.88) / bw, (size.h * 0.84) / bh)));
    setCamera({
      centerX: (ext.minX + ext.maxX) * 0.5,
      centerY: (ext.minY + ext.maxY) * 0.5,
      zoom,
    });
  }, [viewportSize]);

  const refreshMetadata = useCallback(async () => {
    try {
      const [status, layerRes, ltRes] = await Promise.all([
        api.status(),
        api.layers(),
        api.linetypes(),
      ]);
      setLineTool(status.tools.find((t) => t.id === 'line') || null);
      setHistoryState(status.history);
      setDirtyReport(status.dirty);
      setLayers(layerRes.layers);
      setActiveLayerId(layerRes.activeLayerId);
      setLinetypes(ltRes.linetypes);
    } catch (e: any) {
      flashToast(`Backend unreachable: ${e.message}`, true);
    }
  }, [flashToast]);

  const fetchProjection = useCallback(async (cam = camera, size = viewportSize, scale = annotationScale, chunks = showChunks) => {
    const reqId = ++projReqIdRef.current;
    try {
      const resp = await api.project({
        width: size.w,
        height: size.h,
        centerX: cam.centerX,
        centerY: cam.centerY,
        zoom: cam.zoom,
        annotationScale: scale,
        includeChunkBounds: chunks,
        lodCulling: true,
      });
      if (reqId === projReqIdRef.current) {
        setProjection(resp);
      }
    } catch {
      // Transient backend restart errors ignored silently during idle polls
    }
  }, [camera, viewportSize, annotationScale, showChunks]);

  const refreshSelectedDetail = useCallback(async (ids: Set<string>) => {
    if (ids.size !== 1) {
      setSelectedDetail(null);
      return;
    }
    const id = Array.from(ids)[0];
    try {
      const res = await api.getEntity(id);
      if (res.kind === 'LINE') {
        setSelectedDetail({
          entity: res.entity,
          length: res.length ?? 0,
          angleDeg: res.angleDeg ?? 0,
          chunks: res.chunks ?? [],
        });
      } else {
        setSelectedDetail(null);
      }
    } catch {
      setSelectedDetail(null);
    }
  }, []);

  // Initial load
  useEffect(() => {
    void (async () => {
      await refreshMetadata();
      try {
        const { extents } = await api.extents();
        fitExtents(extents);
      } catch {}
    })();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Re-project whenever camera, viewport size, annotation scale, or chunk overlay changes
  useEffect(() => {
    const t = window.setTimeout(() => {
      void fetchProjection();
    }, 18);
    return () => window.clearTimeout(t);
  }, [camera, viewportSize, annotationScale, showChunks, fetchProjection]);

  // Poll dynamic tool lifecycle so auto-unload countdown stays live
  useEffect(() => {
    const iv = window.setInterval(async () => {
      try {
        const { tools } = await api.tools();
        setLineTool(tools.find((t) => t.id === 'line') || null);
      } catch {}
    }, 2000);
    return () => window.clearInterval(iv);
  }, []);

  useEffect(() => {
    void refreshSelectedDetail(selectedIds);
  }, [selectedIds, refreshSelectedDetail]);

  // ---- Tool Activation & Actions ----
  const activateMode = useCallback(async (next: ActiveMode) => {
    setMode(next);
    if (next !== 'line') setLineAnchor(null);
    if (next !== 'dimension') setDimAnchor(null);
    if (next === 'line') {
      logCli('LINE: Specify first point (dynamic plugin auto-loads on execute or click Load).');
    } else if (next === 'dimension') {
      logCli('DIMENSION: Click start point, then end point.');
    } else if (next === 'text') {
      logCli('TEXT: Click insertion point to place scale-aware annotation.');
    }
  }, [logCli]);

  const handleCommitLine = useCallback(async (x1: number, y1: number, x2: number, y2: number, applyOrtho = ortho) => {
    if (Math.hypot(x2 - x1, y2 - y1) < 1e-4) return;
    try {
      const wasUnloaded = lineTool?.state === 'UNLOADED';
      const res = await api.executeLine({ x1, y1, x2, y2, ortho: applyOrtho, layerId: activeLayerId });
      setLineTool(res.tool);
      setHistoryState(res.history);
      setDirtyReport(res.dirtyReport);
      setLineAnchor({ x: res.entity.x2, y: res.entity.y2 });
      if (wasUnloaded) {
        logCli(`Dynamic plugin loaded: ${res.tool.classLoaderTag} in ${res.tool.lastLoadMs.toFixed(2)}ms`);
        flashToast(`LINE module dynamically loaded (${res.tool.classLoaderTag})`);
      }
      logCli(`LINE (${res.entity.x1.toFixed(1)},${res.entity.y1.toFixed(1)}) → (${res.entity.x2.toFixed(1)},${res.entity.y2.toFixed(1)}) [dirty: ${res.dirtyReport.recalculatedEntities}/${res.dirtyReport.totalEntities}]`);
      await fetchProjection();
    } catch (e: any) {
      flashToast(e.message, true);
      logCli(`Error: ${e.message}`);
    }
  }, [activeLayerId, ortho, lineTool, fetchProjection, flashToast, logCli]);

  const handleUndo = useCallback(async () => {
    const r = await api.undo();
    if (r.undone) {
      logCli(`UNDO: ${r.undone}`);
      flashToast(`Undone: ${r.undone}`);
    }
    setHistoryState(r.history);
    setDirtyReport(r.dirtyReport);
    setSelectedIds(new Set());
    await fetchProjection();
  }, [fetchProjection, flashToast, logCli]);

  const handleRedo = useCallback(async () => {
    const r = await api.redo();
    if (r.redone) {
      logCli(`REDO: ${r.redone}`);
      flashToast(`Redone: ${r.redone}`);
    }
    setHistoryState(r.history);
    setDirtyReport(r.dirtyReport);
    await fetchProjection();
  }, [fetchProjection, flashToast, logCli]);

  const handleDeleteSelected = useCallback(async () => {
    if (selectedIds.size === 0) return;
    const res = await api.deleteEntities(Array.from(selectedIds));
    setSelectedIds(new Set());
    setHistoryState(res.history);
    setDirtyReport(res.dirtyReport);
    logCli(`DELETE: Removed ${res.deletedCount} entity(ies).`);
    await fetchProjection();
  }, [selectedIds, fetchProjection, logCli]);

  const handleZoomExtents = useCallback(async () => {
    const { extents } = await api.extents();
    fitExtents(extents);
    logCli('ZOOM E: Fitted camera to drawing extents.');
  }, [fitExtents, logCli]);

  const handleStressTest = useCallback(async (count: number, pattern: 'grid' | 'truss' | 'mixed') => {
    setShowStressMenu(false);
    flashToast(`Generating ${count.toLocaleString()} lines (${pattern})…`);
    try {
      const res = await api.stressTest(count, pattern);
      setSelectedIds(new Set());
      fitExtents(res.extents);
      await refreshMetadata();
      // Slight delay ensures projection updates with new extents
      logCli(`STRESS TEST: ${res.generatedLines.toLocaleString()} lines (${pattern}) in ${res.buildMs}ms across ${res.chunkStats.totalChunks} chunks.`);
      flashToast(`Generated ${res.generatedLines.toLocaleString()} lines across ${res.chunkStats.totalChunks} chunks`);
    } catch (e: any) {
      flashToast(e.message, true);
    }
  }, [fitExtents, refreshMetadata, flashToast, logCli]);

  const handleSketchCommit = useCallback(async (detection: SketchDetectionResult, layerId: string) => {
    const res = await api.commitSketch(detection.invocations, layerId);
    setLineTool(res.tool);
    await refreshMetadata();
    fitExtents(res.extents);
    logCli(`SKETCH→CAD: Reconstructed ${res.reconstructedCount} lines via dynamic LINE tool on layer ${layerId}.`);
    flashToast(`Reconstructed ${res.reconstructedCount} CAD lines from sketch!`);
  }, [fitExtents, refreshMetadata, flashToast, logCli]);

  // ---- Keyboard shortcuts ----
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement;
      const inInput = target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.tagName === 'SELECT';

      if (e.key === 'F8') { e.preventDefault(); setOrtho((v) => !v); return; }
      if (e.key === 'F3') { e.preventDefault(); setSnapModes((m) => ({ ...m, enabled: !m.enabled })); return; }
      if (e.key === 'Escape') {
        setLineAnchor(null);
        setDimAnchor(null);
        setSelectedIds(new Set());
        setMode('select');
        setShowStressMenu(false);
        return;
      }
      if (inInput) return;

      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'z') {
        e.preventDefault();
        if (e.shiftKey) void handleRedo();
        else void handleUndo();
        return;
      }
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'y') {
        e.preventDefault();
        void handleRedo();
        return;
      }
      if (e.key === 'Delete' || e.key === 'Backspace') {
        void handleDeleteSelected();
        return;
      }
      if (e.key === ' ') {
        spaceDownRef.current = true;
        return;
      }
      switch (e.key.toLowerCase()) {
        case 'l': void activateMode('line'); break;
        case 'v': void activateMode('select'); break;
        case 'h': void activateMode('pan'); break;
        case 'd': void activateMode('dimension'); break;
        case 't': void activateMode('text'); break;
        case 'g': setShowGrid((v) => !v); break;
        case 'z': void handleZoomExtents(); break;
      }
    };
    const onKeyUp = (e: KeyboardEvent) => {
      if (e.key === ' ') spaceDownRef.current = false;
    };
    window.addEventListener('keydown', onKeyDown);
    window.addEventListener('keyup', onKeyUp);
    return () => {
      window.removeEventListener('keydown', onKeyDown);
      window.removeEventListener('keyup', onKeyUp);
    };
  }, [activateMode, handleDeleteSelected, handleRedo, handleUndo, handleZoomExtents]);

  // ---- Pointer Events ----
  const handleResize = useCallback((w: number, h: number) => {
    setViewportSize((prev) => (prev.w === w && prev.h === h ? prev : { w, h }));
  }, []);

  const handlePointerMove = useCallback((sx: number, sy: number, wx: number, wy: number, buttons: number) => {
    if (panRef.current.active && (buttons & 4 || buttons & 1)) {
      const dx = sx - panRef.current.sx;
      const dy = sy - panRef.current.sy;
      setCamera((c) => ({
        ...c,
        centerX: panRef.current.cx - dx / c.zoom,
        centerY: panRef.current.cy + dy / c.zoom,
      }));
      return;
    }

    if (dragBoxRef.current) {
      dragBoxRef.current = { ...dragBoxRef.current, sx2: sx, sy2: sy, wx2: wx, wy2: wy };
      setDragBox({
        sx1: dragBoxRef.current.sx1,
        sy1: dragBoxRef.current.sy1,
        sx2: sx,
        sy2: sy,
      });
      return;
    }

    setCursorWorld({ x: wx, y: wy });

    // Throttled chunk-local OSNAP query to Java backend
    if (snapModes.enabled && (mode === 'line' || mode === 'dimension' || mode === 'text')) {
      if (osnapTimerRef.current) window.clearTimeout(osnapTimerRef.current);
      osnapTimerRef.current = window.setTimeout(async () => {
        try {
          const apertureWorld = 12 / camera.zoom;
          const anchor = mode === 'line' ? lineAnchor : mode === 'dimension' ? dimAnchor : null;
          const res = await api.osnap({
            wx,
            wy,
            apertureWorld,
            anchorX: anchor?.x ?? null,
            anchorY: anchor?.y ?? null,
            modes: snapModes,
          });
          setSnap(res);
        } catch {}
      }, 22);
    } else if (snap?.snapped) {
      setSnap(null);
    }
  }, [camera.zoom, dimAnchor, lineAnchor, mode, snap, snapModes]);

  const handlePointerDown = useCallback(async (sx: number, sy: number, wx: number, wy: number, button: number, shiftKey: boolean) => {
    // Middle mouse, Space+drag, or Pan tool
    if (button === 1 || mode === 'pan' || spaceDownRef.current) {
      panRef.current = { active: true, sx, sy, cx: camera.centerX, cy: camera.centerY };
      return;
    }
    // Right-click ends active LINE chaining cleanly
    if (button === 2) {
      setLineAnchor(null);
      setDimAnchor(null);
      return;
    }
    if (button !== 0) return;

    const pt = snap?.snapped ? { x: snap.x, y: snap.y } : { x: wx, y: wy };

    if (mode === 'line') {
      if (!lineAnchor) {
        setLineAnchor(pt);
        logCli(`LINE start: (${pt.x.toFixed(1)}, ${pt.y.toFixed(1)}) — click next point or right-click/Esc to finish.`);
      } else {
        await handleCommitLine(lineAnchor.x, lineAnchor.y, pt.x, pt.y);
      }
      return;
    }

    if (mode === 'dimension') {
      if (!dimAnchor) {
        setDimAnchor(pt);
      } else {
        const res = await api.addAnnotation({
          kind: 'DIMENSION',
          x1: dimAnchor.x,
          y1: dimAnchor.y,
          x2: pt.x,
          y2: pt.y,
          offset: -18 / Math.max(0.4, Math.min(2, camera.zoom * 0.4)),
          baseHeight: 7.0,
          layerId: 'ANNOT',
        });
        setDimAnchor(null);
        logCli(`DIMENSION added (${res.annotation.id}).`);
        await fetchProjection();
        await refreshMetadata();
      }
      return;
    }

    if (mode === 'text') {
      const label = window.prompt('Enter annotation text (scales proportionally with annotation scale):', 'NOTE');
      if (label && label.trim()) {
        await api.addAnnotation({
          kind: 'TEXT',
          x1: pt.x,
          y1: pt.y,
          x2: pt.x,
          y2: pt.y,
          text: label.trim(),
          baseHeight: 7.0,
          layerId: 'ANNOT',
        });
        logCli(`TEXT annotation "${label.trim()}" placed.`);
        await fetchProjection();
        await refreshMetadata();
      }
      return;
    }

    // Select mode: hit test or start Window/Crossing box drag
    const hit = await api.hitSelect(wx, wy, 7 / camera.zoom);
    if (hit.found) {
      setSelectedIds((prev) => {
        const next = shiftKey ? new Set(prev) : new Set<string>();
        if (next.has(hit.entityId)) next.delete(hit.entityId);
        else next.add(hit.entityId);
        return next;
      });
    } else {
      if (!shiftKey) setSelectedIds(new Set());
      dragBoxRef.current = { sx1: sx, sy1: sy, wx1: wx, wy1: wy, sx2: sx, sy2: sy, wx2: wx, wy2: wy };
    }
  }, [camera.centerX, camera.centerY, camera.zoom, dimAnchor, fetchProjection, handleCommitLine, lineAnchor, logCli, mode, refreshMetadata, snap]);

  const handlePointerUp = useCallback(async (_sx: number, _sy: number, _wx: number, _wy: number, _button: number) => {
    panRef.current.active = false;
    if (dragBoxRef.current) {
      const b = dragBoxRef.current;
      dragBoxRef.current = null;
      setDragBox(null);
      if (Math.hypot(b.sx2 - b.sx1, b.sy2 - b.sy1) > 6) {
        const crossing = b.sx2 < b.sx1;
        const { entityIds } = await api.boxSelect(b.wx1, b.wy1, b.wx2, b.wy2, crossing);
        setSelectedIds(new Set(entityIds));
        logCli(`${crossing ? 'CROSSING' : 'WINDOW'} select: ${entityIds.length} entity(ies).`);
      }
    }
  }, [logCli]);

  const handleWheel = useCallback((sx: number, sy: number, deltaY: number) => {
    const factor = deltaY < 0 ? 1.18 : 1 / 1.18;
    setCamera((c) => {
      const wx = c.centerX + (sx - viewportSize.w * 0.5) / c.zoom;
      const wy = c.centerY - (sy - viewportSize.h * 0.5) / c.zoom;
      const nextZoom = Math.max(0.02, Math.min(100, c.zoom * factor));
      return {
        zoom: nextZoom,
        centerX: wx - (sx - viewportSize.w * 0.5) / nextZoom,
        centerY: wy + (sy - viewportSize.h * 0.5) / nextZoom,
      };
    });
  }, [viewportSize]);

  // ---- Interactive CLI Parser ----
  const handleCliSubmit = useCallback(async (raw: string) => {
    logCli(`> ${raw}`);
    const upper = raw.trim().toUpperCase();

    // Parse coordinate inputs directly when in LINE mode (x,y | @dx,dy | @len<angle)
    const absMatch = raw.match(/^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*$/);
    const relMatch = raw.match(/^\s*@\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*$/);
    const polarMatch = raw.match(/^\s*@\s*(\d+(?:\.\d+)?)\s*<\s*(-?\d+(?:\.\d+)?)\s*$/);

    if (mode === 'line' && absMatch) {
      const x = parseFloat(absMatch[1]);
      const y = parseFloat(absMatch[2]);
      if (!lineAnchor) setLineAnchor({ x, y });
      else await handleCommitLine(lineAnchor.x, lineAnchor.y, x, y, false);
      return;
    }
    if (mode === 'line' && lineAnchor && relMatch) {
      const dx = parseFloat(relMatch[1]);
      const dy = parseFloat(relMatch[2]);
      await handleCommitLine(lineAnchor.x, lineAnchor.y, lineAnchor.x + dx, lineAnchor.y + dy, false);
      return;
    }
    if (mode === 'line' && lineAnchor && polarMatch) {
      const len = parseFloat(polarMatch[1]);
      const rad = (parseFloat(polarMatch[2]) * Math.PI) / 180;
      await handleCommitLine(lineAnchor.x, lineAnchor.y, lineAnchor.x + Math.cos(rad) * len, lineAnchor.y + Math.sin(rad) * len, false);
      return;
    }

    if (upper === 'LINE' || upper === 'L') { await activateMode('line'); return; }
    if (upper === 'ORTHO') { setOrtho((v) => !v); logCli(`ORTHO toggled ${!ortho ? 'ON' : 'OFF'}.`); return; }
    if (upper === 'GRID') { setShowGrid((v) => !v); logCli(`GRID toggled ${!showGrid ? 'ON' : 'OFF'}.`); return; }
    if (upper === 'CHUNKS') { setShowChunks((v) => !v); logCli(`Chunk overlay ${!showChunks ? 'ON' : 'OFF'}.`); return; }
    if (upper === 'OSNAP') { setSnapModes((m) => ({ ...m, enabled: !m.enabled })); logCli(`OSNAP toggled ${!snapModes.enabled ? 'ON' : 'OFF'}.`); return; }
    if (upper === 'DXF') { setFileModalTab('dxf'); return; }
    if (upper === 'SKETCH') { setShowSketchModal(true); return; }

    try {
      const res = await api.cli(raw);
      logCli(res.message);
      if (res.type === 'EXTENTS' && res.extents) {
        fitExtents(res.extents);
        await refreshMetadata();
        await fetchProjection();
      } else if (res.type === 'REFRESH' || res.type === 'STATUS') {
        await refreshMetadata();
        await fetchProjection();
      }
    } catch (e: any) {
      logCli(`Error: ${e.message}`);
    }
  }, [activateMode, fetchProjection, fitExtents, handleCommitLine, lineAnchor, logCli, mode, ortho, refreshMetadata, showChunks, showGrid, snapModes.enabled]);

  const promptLabel =
    mode === 'line'
      ? lineAnchor
        ? 'LINE next pt:'
        : 'LINE first pt:'
      : mode === 'dimension'
        ? dimAnchor
          ? 'DIM end pt:'
          : 'DIM start pt:'
        : 'Command:';

  return (
    <div className="cad-shell">
      {/* Top Studio Ribbon */}
      <header className="cad-header">
        <div className="ribbon-group">
          <div className="brand-group">
            <div className="brand-mark"><Compass size={14} /></div>
            <div>
              <div className="brand-title">DraftCore CAD</div>
              <div className="brand-sub">Java 21 · Single-Tool Architecture</div>
            </div>
          </div>

          <button className={`cad-btn ${mode === 'line' ? 'active' : ''}`} onClick={() => void activateMode('line')} title="Line Tool (L) — dynamically loaded Java module">
            <span className={`status-dot ${lineTool?.state === 'LOADED' ? 'loaded' : 'unloaded'}`} />
            <Minus size={14} style={{ transform: 'rotate(-30deg)' }} />
            LINE
          </button>
          <button className={`cad-btn ${mode === 'select' ? 'active' : ''}`} onClick={() => void activateMode('select')} title="Select (V)">
            <MousePointer2 size={13} /> Select
          </button>
          <button className={`cad-btn ${mode === 'dimension' ? 'active' : ''}`} onClick={() => void activateMode('dimension')} title="Linear Dimension (D)">
            <Ruler size={13} /> Dim
          </button>
          <button className={`cad-btn ${mode === 'text' ? 'active' : ''}`} onClick={() => void activateMode('text')} title="Scale-aware Text (T)">
            <Type size={13} /> Text
          </button>

          <div className="ribbon-sep" />

          <button className="cad-btn icon-only" disabled={!historyState.canUndo} onClick={() => void handleUndo()} title="Undo (Ctrl+Z)">
            <Undo2 size={14} />
          </button>
          <button className="cad-btn icon-only" disabled={!historyState.canRedo} onClick={() => void handleRedo()} title="Redo (Ctrl+Y)">
            <Redo2 size={14} />
          </button>
          <button className="cad-btn icon-only" onClick={() => void handleZoomExtents()} title="Zoom Extents (Z)">
            <Maximize2 size={14} />
          </button>
        </div>

        <div className="ribbon-group">
          <label style={{ fontSize: 11, color: 'var(--text-muted)', marginRight: 2 }}>Annot Scale</label>
          <select
            className="cad-select"
            value={annotationScale}
            onChange={(e) => setAnnotationScale(Number(e.target.value))}
            title="Annotations scale proportionally with selected scale"
          >
            <option value={0.5}>1:0.5</option>
            <option value={1}>1:1</option>
            <option value={1.5}>1:1.5</option>
            <option value={2}>1:2</option>
            <option value={4}>1:4</option>
            <option value={10}>1:10</option>
          </select>

          <button
            className={`cad-btn ${showChunks ? 'active' : 'outlined'}`}
            onClick={() => setShowChunks((v) => !v)}
            title="Show spatial tile chunks loaded on demand"
          >
            <Grid3x3 size={13} /> Chunks
          </button>

          <div className="menu-wrap">
            <button className="cad-btn outlined" onClick={() => setShowStressMenu((v) => !v)}>
              <Zap size={13} color="#f59e0b" /> Stress Test
            </button>
            {showStressMenu && (
              <div className="popover-menu">
                <div className="popover-label">Architectural Grid</div>
                <button className="popover-item" onClick={() => void handleStressTest(10000, 'grid')}>
                  10,000 lines <span>floorplan</span>
                </button>
                <button className="popover-item" onClick={() => void handleStressTest(25000, 'grid')}>
                  25,000 lines <span>floorplan</span>
                </button>
                <button className="popover-item" onClick={() => void handleStressTest(50000, 'grid')}>
                  50,000 lines <span>heavy</span>
                </button>
                <div className="popover-label">Other Patterns</div>
                <button className="popover-item" onClick={() => void handleStressTest(15000, 'truss')}>
                  15,000 lines <span>radial truss</span>
                </button>
                <button className="popover-item" onClick={() => void handleStressTest(20000, 'mixed')}>
                  20,000 lines <span>multi-zone</span>
                </button>
                <div className="popover-label">Reset</div>
                <button className="popover-item" onClick={async () => {
                  setShowStressMenu(false);
                  const r = await api.loadSample();
                  fitExtents(r.extents);
                  await refreshMetadata();
                  logCli('Loaded starter studio blueprint.');
                }}>
                  Starter Blueprint <span>sample</span>
                </button>
              </div>
            )}
          </div>

          <button className="cad-btn outlined" onClick={() => setFileModalTab('dxf')}>
            <FolderOpen size={13} /> DXF / .lin
          </button>

          <button className="cad-btn primary" onClick={() => setShowSketchModal(true)}>
            <Sparkles size={13} /> Sketch→CAD
          </button>
        </div>
      </header>

      {/* Main Drafting Workspace */}
      <div className="cad-workspace">
        <nav className="left-strip" aria-label="Quick CAD Tools">
          <button className={`tool-tile ${mode === 'select' ? 'active' : ''}`} onClick={() => void activateMode('select')} title="Select / Box Select (V)">
            <MousePointer2 size={16} />
          </button>
          <button className={`tool-tile ${mode === 'line' ? 'active' : ''}`} onClick={() => void activateMode('line')} title="LINE Tool (L) — Single Dynamic Plugin">
            <Minus size={18} style={{ transform: 'rotate(-35deg)' }} />
            <span className={`status-dot mini-dot ${lineTool?.state === 'LOADED' ? 'loaded' : 'unloaded'}`} />
          </button>
          <button className={`tool-tile ${mode === 'dimension' ? 'active' : ''}`} onClick={() => void activateMode('dimension')} title="Linear Dimension (D)">
            <Ruler size={16} />
          </button>
          <button className={`tool-tile ${mode === 'text' ? 'active' : ''}`} onClick={() => void activateMode('text')} title="Text Annotation (T)">
            <Type size={16} />
          </button>
          <button className={`tool-tile ${mode === 'pan' ? 'active' : ''}`} onClick={() => void activateMode('pan')} title="Pan Canvas (H / Space / Middle-click)">
            <Hand size={16} />
          </button>

          <div className="tool-tile-divider" />

          <button className="tool-tile" onClick={() => void handleZoomExtents()} title="Zoom Extents (Z)">
            <Maximize2 size={15} />
          </button>
          <button className={`tool-tile ${showChunks ? 'active' : ''}`} onClick={() => setShowChunks((v) => !v)} title="Toggle Spatial Chunk Boundaries">
            <Grid3x3 size={15} />
          </button>
        </nav>

        <div style={{ flex: 1, position: 'relative', display: 'flex', minWidth: 0 }}>
          <CadCanvas
            projection={projection}
            camera={camera}
            mode={mode}
            showGrid={showGrid}
            showChunks={showChunks}
            ortho={ortho}
            selectedIds={selectedIds}
            lineAnchor={lineAnchor}
            dimAnchor={dimAnchor}
            cursorWorld={cursorWorld}
            snap={snap}
            dragBox={dragBox}
            onResize={handleResize}
            onPointerMove={handlePointerMove}
            onPointerDown={handlePointerDown}
            onPointerUp={handlePointerUp}
            onWheel={handleWheel}
            onDoubleClick={() => void handleZoomExtents()}
            onContextMenu={(e) => e.preventDefault()}
          />

          <div className="canvas-banner">
            <span>Mode: <strong>{mode.toUpperCase()}</strong></span>
            {projection?.telemetry && (
              <>
                <span>Culled: <strong>{projection.telemetry.clippedOut + projection.telemetry.subPixelCulled}</strong></span>
                {snap?.snapped && <span>OSNAP: <strong>{snap.type}</strong> ({snap.queryMs.toFixed(2)}ms)</span>}
              </>
            )}
          </div>

          {toast && (
            <div className={`canvas-toast ${toast.error ? 'error' : ''}`}>
              {toast.text}
            </div>
          )}
        </div>

        <RightInspector
          lineTool={lineTool}
          dirtyReport={dirtyReport}
          onLoadTool={async () => {
            const { tool } = await api.loadTool('line');
            setLineTool(tool);
            logCli(`Loaded LINE plugin via ${tool.classLoaderTag} in ${tool.lastLoadMs.toFixed(2)}ms`);
            flashToast(`LINE loaded (${tool.classLoaderTag})`);
          }}
          onUnloadTool={async () => {
            const { tool } = await api.unloadTool('line');
            setLineTool(tool);
            logCli(`Unloaded LINE plugin (total unloads: ${tool.unloadCount}).`);
            flashToast('LINE module unloaded from ClassLoader');
          }}
          onChangeTtl={async (sec) => {
            const { tools } = await api.setToolTtl(sec);
            setLineTool(tools.find((t) => t.id === 'line') || null);
            logCli(`Tool idle auto-unload TTL set to ${sec}s.`);
          }}
          selectedEntity={selectedDetail}
          selectedCount={selectedIds.size}
          onUpdateLine={async (id, patch) => {
            const res = await api.updateLine(id, patch);
            setHistoryState(res.history);
            setDirtyReport(res.dirtyReport);
            await refreshSelectedDetail(selectedIds);
            await fetchProjection();
          }}
          onDeleteSelected={() => void handleDeleteSelected()}
          layers={layers}
          activeLayerId={activeLayerId}
          linetypes={linetypes}
          onSetActiveLayer={async (id) => {
            setActiveLayerId(id);
            await api.setActiveLayer(id);
          }}
          onToggleLayerVisible={async (layer) => {
            const res = await api.updateLayer(layer.id, { ...layer, visible: !layer.visible });
            setLayers(res.layers);
            await fetchProjection();
          }}
          onToggleLayerLocked={async (layer) => {
            const res = await api.updateLayer(layer.id, { ...layer, locked: !layer.locked });
            setLayers(res.layers);
          }}
          onUpdateLayerStyle={async (layer, patch) => {
            const res = await api.updateLayer(layer.id, { ...layer, ...patch });
            setLayers(res.layers);
            await fetchProjection();
          }}
          onCreateLayer={async (name, color, linetype) => {
            const res = await api.createLayer({ name, color, linetype, visible: true, locked: false, lineweight: 1.3 });
            setLayers(res.layers);
            setActiveLayerId(res.layer.id);
            await api.setActiveLayer(res.layer.id);
            logCli(`Created layer "${res.layer.name}".`);
          }}
          onDeleteLayer={async (id) => {
            const res = await api.deleteLayer(id);
            setLayers(res.layers);
            setActiveLayerId(res.activeLayerId);
            await fetchProjection();
          }}
          snapModes={snapModes}
          onChangeSnapModes={setSnapModes}
        />
      </div>

      <CommandBar
        history={cliHistory}
        promptLabel={promptLabel}
        onSubmitCommand={handleCliSubmit}
        cursorWorld={cursorWorld}
        ortho={ortho}
        showGrid={showGrid}
        showChunks={showChunks}
        snapModes={snapModes}
        annotationScale={annotationScale}
        telemetry={projection?.telemetry ?? null}
        lineTool={lineTool}
        onToggleOrtho={() => setOrtho((v) => !v)}
        onToggleGrid={() => setShowGrid((v) => !v)}
        onToggleChunks={() => setShowChunks((v) => !v)}
        onToggleOsnap={() => setSnapModes((m) => ({ ...m, enabled: !m.enabled }))}
      />

      {showSketchModal && (
        <SketchModal
          onClose={() => setShowSketchModal(false)}
          onCommit={handleSketchCommit}
        />
      )}

      {fileModalTab && (
        <FileIoModal
          initialTab={fileModalTab}
          linetypes={linetypes}
          onClose={() => setFileModalTab(null)}
          onChanged={async (message, extents) => {
            logCli(message);
            await refreshMetadata();
            if (extents) fitExtents(extents);
            await fetchProjection();
          }}
        />
      )}
    </div>
  );
}

export default App;
