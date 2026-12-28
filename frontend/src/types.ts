export interface BoundingBox {
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
}

export interface Layer {
  id: string;
  name: string;
  color: string;
  linetype: string;
  visible: boolean;
  locked: boolean;
  lineweight: number;
}

export interface LineType {
  name: string;
  description: string;
  pattern: number[];
  custom: boolean;
}

export interface LineEntity {
  id: string;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  layerId: string;
  linetype: string;
  colorOverride: string | null;
  lineweight: number;
  source: string;
  confidence: number;
  updatedAt: number;
}

export interface ToolDescriptor {
  id: string;
  displayName: string;
  className: string;
  state: 'LOADED' | 'UNLOADED';
  version: string;
  loadCount: number;
  unloadCount: number;
  executionCount: number;
  lastLoadMs: number;
  idleTimeoutSeconds: number;
  idleRemainingSeconds: number;
  classLoaderTag: string | null;
  estimatedHeapDeltaBytes: number;
  lastUnloadReason: string | null;
}

export interface ProjectedLine {
  id: string;
  sx1: number;
  sy1: number;
  sx2: number;
  sy2: number;
  color: string;
  lineweight: number;
  dash: number[];
  layerId: string;
  locked: boolean;
  source: string;
  confidence: number;
}

export interface ProjectedPoint {
  id: string;
  sx: number;
  sy: number;
  x: number;
  y: number;
  z: number;
  label: string;
  color: string;
}

export interface ProjectedAnnotation {
  id: string;
  kind: 'TEXT' | 'DIMENSION';
  sx1: number;
  sy1: number;
  sx2: number;
  sy2: number;
  offsetPx: number;
  text: string;
  fontSizePx: number;
  color: string;
  layerId: string;
}

export interface ChunkRect {
  key: string;
  sx: number;
  sy: number;
  w: number;
  h: number;
  visible: boolean;
}

export interface ProjectionTelemetry {
  projectionMs: number;
  chunkLoadMs: number;
  visibleChunks: number;
  hotChunks: number;
  totalChunks: number;
  rawInChunks: number;
  projectedLines: number;
  clippedOut: number;
  subPixelCulled: number;
  hiddenByLayer: number;
  totalLines: number;
  cacheHits: number;
  cacheMisses: number;
  lodStride: number;
}

export interface ProjectionResponse {
  lines: ProjectedLine[];
  points: ProjectedPoint[];
  annotations: ProjectedAnnotation[];
  chunks: ChunkRect[];
  telemetry: ProjectionTelemetry;
  viewportWorld: BoundingBox;
}

export interface SnapModes {
  enabled: boolean;
  endpoint: boolean;
  midpoint: boolean;
  intersection: boolean;
  perpendicular: boolean;
  nearest: boolean;
  point: boolean;
  grid: boolean;
  gridSize: number;
}

export interface SnapResult {
  snapped: boolean;
  type: 'NONE' | 'ENDPOINT' | 'INTERSECTION' | 'MIDPOINT' | 'PERPENDICULAR' | 'NEAREST' | 'POINT' | 'GRID';
  x: number;
  y: number;
  entityId: string | null;
  distanceWorld: number;
  candidatesEvaluated: number;
  chunksScanned: number;
  queryMs: number;
}

export interface HistoryState {
  canUndo: boolean;
  canRedo: boolean;
  undoDepth: number;
  redoDepth: number;
  lastAction: string | null;
}

export interface DirtyReport {
  dirtyChunksProcessed: number;
  recalculatedEntities: number;
  totalEntities: number;
  totalChunks: number;
  intersectionsFoundInDirty: number;
  recomputeMs: number;
}

export interface EngineStatus {
  runtime: string;
  tools: ToolDescriptor[];
  chunks: {
    chunkSize: number;
    totalChunks: number;
    hotChunks: number;
    lastVisibleChunks: number;
    dirtyChunkCount: number;
    totalLines: number;
    totalPoints: number;
    totalAnnotations: number;
  };
  dirty: DirtyReport;
  history: HistoryState;
  memory: { usedMb: number; totalMb: number; maxMb: number };
  activeLayerId: string;
  sketchDetectors: {
    offlineCv: { name: string; available: boolean; detail: string };
    visionLlm: { name: string; available: boolean; detail: string };
  };
}

export interface SketchInvocation {
  tool: string;
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  nx1: number;
  ny1: number;
  nx2: number;
  ny2: number;
  confidence: number;
  linetype: string;
  layerId: string;
}

export interface SketchDetectionResult {
  detectorName: string;
  mode: string;
  fallbackUsed: boolean;
  note: string;
  imageWidth: number;
  imageHeight: number;
  edgePixelsFound: number;
  processMs: number;
  invocations: SketchInvocation[];
}

export type ActiveMode = 'select' | 'line' | 'dimension' | 'text' | 'pan';

export interface CameraState {
  centerX: number;
  centerY: number;
  zoom: number;
}
