import type {
  BoundingBox,
  ChunkFetchResponse,
  EngineStatus,
  Layer,
  LineEntity,
  LineType,
  OverviewResponse,
  ProjectionResponse,
  SketchDetectionResult,
  SketchInvocation,
  SnapModes,
  SnapResult,
  ToolDescriptor,
} from './types';

async function jsonFetch<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    headers: { 'Content-Type': 'application/json', ...(init?.headers || {}) },
    ...init,
  });
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw new Error(data.error || `HTTP ${res.status}`);
  }
  return data as T;
}

export const api = {
  health: () => jsonFetch<{ ok: boolean; java: string }>('/api/health'),
  status: () => jsonFetch<EngineStatus>('/api/engine/status'),
  extents: () => jsonFetch<{ extents: BoundingBox }>('/api/drawing/extents'),
  loadSample: () => jsonFetch<{ ok: boolean; extents: BoundingBox }>('/api/drawing/sample', { method: 'POST' }),
  clearDrawing: () => jsonFetch<{ ok: boolean }>('/api/drawing/clear', { method: 'POST' }),

  // Dynamic tools
  tools: () => jsonFetch<{ tools: ToolDescriptor[] }>('/api/tools'),
  loadTool: (id: string) => jsonFetch<{ tool: ToolDescriptor }>(`/api/tools/${id}/load`, { method: 'POST' }),
  unloadTool: (id: string) => jsonFetch<{ tool: ToolDescriptor }>(`/api/tools/${id}/unload`, { method: 'POST' }),
  setToolTtl: (idleTimeoutSeconds: number) =>
    jsonFetch<{ tools: ToolDescriptor[] }>('/api/tools/config', {
      method: 'POST',
      body: JSON.stringify({ idleTimeoutSeconds }),
    }),
  executeLine: (params: {
    x1: number;
    y1: number;
    x2: number;
    y2: number;
    ortho?: boolean;
    layerId?: string;
    linetype?: string;
    clientOpId?: string;
  }) =>
    jsonFetch<{ entity: LineEntity; tool: ToolDescriptor; dirtyReport: any; history: any; deduplicated?: boolean }>(
      '/api/tools/line/execute',
      { method: 'POST', body: JSON.stringify(params) }
    ),

  // Viewport projection pipeline & OSNAP
  project: (payload: {
    width: number;
    height: number;
    centerX: number;
    centerY: number;
    zoom: number;
    annotationScale: number;
    includeChunkBounds: boolean;
    lodCulling: boolean;
  }) =>
    jsonFetch<ProjectionResponse>('/api/viewport/project', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  fetchChunks: (payload: {
    minX: number;
    minY: number;
    maxX: number;
    maxY: number;
    knownVersions?: Record<string, number>;
    epoch?: number | null;
  }) =>
    jsonFetch<ChunkFetchResponse>('/api/chunks/fetch', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  fetchOverview: (payload: {
    minX: number;
    minY: number;
    maxX: number;
    maxY: number;
  }) =>
    jsonFetch<OverviewResponse>('/api/chunks/overview', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  osnap: (payload: {
    wx: number;
    wy: number;
    apertureWorld: number;
    anchorX?: number | null;
    anchorY?: number | null;
    modes: SnapModes;
  }) =>
    jsonFetch<SnapResult>('/api/osnap', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  // Entities & selection
  hitSelect: (wx: number, wy: number, toleranceWorld: number) =>
    jsonFetch<{ entityId: string; found: boolean }>('/api/select/hit', {
      method: 'POST',
      body: JSON.stringify({ wx, wy, toleranceWorld }),
    }),
  boxSelect: (x1: number, y1: number, x2: number, y2: number, crossing: boolean) =>
    jsonFetch<{ entityIds: string[] }>('/api/select/box', {
      method: 'POST',
      body: JSON.stringify({ x1, y1, x2, y2, crossing }),
    }),
  getEntity: (id: string) =>
    jsonFetch<{ kind: string; entity: LineEntity; length?: number; angleDeg?: number; chunks?: string[] }>(
      `/api/entities/${encodeURIComponent(id)}`
    ),
  updateLine: (id: string, patch: Partial<LineEntity>) =>
    jsonFetch<{ entity: LineEntity; length: number; angleDeg: number; dirtyReport: any; history: any }>(
      `/api/entities/${encodeURIComponent(id)}`,
      { method: 'PUT', body: JSON.stringify(patch) }
    ),
  deleteEntities: (ids: string[]) =>
    jsonFetch<{ deletedCount: number; dirtyReport: any; history: any }>('/api/entities', {
      method: 'DELETE',
      body: JSON.stringify({ ids }),
    }),

  // Undo / Redo / CLI
  undo: () => jsonFetch<{ undone: string | null; history: any; dirtyReport: any }>('/api/command/undo', { method: 'POST' }),
  redo: () => jsonFetch<{ redone: string | null; history: any; dirtyReport: any }>('/api/command/redo', { method: 'POST' }),
  cli: (command: string) =>
    jsonFetch<{ type: string; message: string; extents?: BoundingBox; command?: string }>(
      '/api/command/cli',
      { method: 'POST', body: JSON.stringify({ command }) }
    ),

  // Layers & Linetypes
  layers: () => jsonFetch<{ layers: Layer[]; activeLayerId: string }>('/api/layers'),
  setActiveLayer: (layerId: string) =>
    jsonFetch<{ activeLayerId: string }>('/api/layers/active', {
      method: 'POST',
      body: JSON.stringify({ layerId }),
    }),
  createLayer: (layer: Partial<Layer>) =>
    jsonFetch<{ layer: Layer; layers: Layer[] }>('/api/layers', {
      method: 'POST',
      body: JSON.stringify(layer),
    }),
  updateLayer: (id: string, layer: Layer) =>
    jsonFetch<{ layer: Layer; layers: Layer[] }>(`/api/layers/${encodeURIComponent(id)}`, {
      method: 'PUT',
      body: JSON.stringify(layer),
    }),
  deleteLayer: (id: string) =>
    jsonFetch<{ deleted: boolean; layers: Layer[]; activeLayerId: string }>(
      `/api/layers/${encodeURIComponent(id)}`,
      { method: 'DELETE' }
    ),
  linetypes: () => jsonFetch<{ linetypes: LineType[] }>('/api/linetypes'),
  importLin: (content: string) =>
    jsonFetch<{ importedCount: number; imported: LineType[]; linetypes: LineType[] }>(
      '/api/linetypes/import',
      { method: 'POST', body: JSON.stringify({ content }) }
    ),

  // Points & Annotations
  importPoints: (content: string, layerId: string) =>
    jsonFetch<{ importedCount: number; extents: BoundingBox }>('/api/points/import', {
      method: 'POST',
      body: JSON.stringify({ content, layerId }),
    }),
  addAnnotation: (payload: {
    kind: 'TEXT' | 'DIMENSION';
    x1: number;
    y1: number;
    x2: number;
    y2: number;
    offset?: number;
    text?: string;
    baseHeight?: number;
    layerId?: string;
  }) =>
    jsonFetch<{ annotation: any }>('/api/annotations', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  // DXF I/O
  importDxf: (content: string, replace: boolean) =>
    jsonFetch<{
      linesImported: number;
      pointsImported: number;
      annotationsImported: number;
      layersImported: number;
      linetypesImported: number;
      skippedEntities: number;
      extents: BoundingBox;
    }>('/api/dxf/import', { method: 'POST', body: JSON.stringify({ content, replace }) }),

  // Sketch-to-CAD
  detectSketch: (payload: {
    imageBase64?: string;
    edgeThreshold: number;
    minLineLengthPx: number;
    orthogonalize: boolean;
    snapCorners: boolean;
    mode: 'offline_cv' | 'vision_llm';
  }) =>
    jsonFetch<{ detection: SketchDetectionResult; previewImage: string }>('/api/sketch/detect', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  commitSketch: (invocations: SketchInvocation[], layerId: string) =>
    jsonFetch<{ reconstructedCount: number; tool: ToolDescriptor; extents: BoundingBox }>(
      '/api/sketch/commit',
      { method: 'POST', body: JSON.stringify({ invocations, layerId }) }
    ),

  // Stress test
  stressTest: (count: number, pattern: 'grid' | 'truss' | 'mixed') =>
    jsonFetch<{ generatedLines: number; buildMs: number; extents: BoundingBox; chunkStats: any }>(
      '/api/stress-test',
      { method: 'POST', body: JSON.stringify({ count, pattern }) }
    ),
};
