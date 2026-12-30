import type {
  BoundingBox,
  CameraState,
  ChunkRect,
  Layer,
  LineType,
  ProjectedAnnotation,
  ProjectedLine,
  ProjectedPoint,
  ProjectionResponse,
} from './types';
import type { CachedChunkRecord } from './chunkCache';

const INSIDE = 0;
const LEFT = 1;
const RIGHT = 2;
const BOTTOM = 4;
const TOP = 8;

// Zoom-based LOD thresholds
export const OVERVIEW_ZOOM_THRESHOLD = 0.22;
export const DASH_ZOOM_THRESHOLD = 0.35;
export const POINT_ZOOM_THRESHOLD = 0.25;
export const MIN_TEXT_FONT_PX = 6;

function outCode(x: number, y: number, b: BoundingBox): number {
  let code = INSIDE;
  if (x < b.minX) code |= LEFT;
  else if (x > b.maxX) code |= RIGHT;
  if (y < b.minY) code |= BOTTOM;
  else if (y > b.maxY) code |= TOP;
  return code;
}

/**
 * Liang-Barsky / Cohen-Sutherland viewport segment clip matching backend GeometryMath.
 */
function clipSegment(
  x1: number,
  y1: number,
  x2: number,
  y2: number,
  box: BoundingBox
): [number, number, number, number] | null {
  let ax = x1;
  let ay = y1;
  let bx = x2;
  let by = y2;
  let c1 = outCode(ax, ay, box);
  let c2 = outCode(bx, by, box);

  for (let iter = 0; iter < 16; iter++) {
    if ((c1 | c2) === 0) return [ax, ay, bx, by];
    if ((c1 & c2) !== 0) return null;
    const out = c1 !== 0 ? c1 : c2;
    let x = 0;
    let y = 0;
    if ((out & TOP) !== 0) {
      x = ax + ((bx - ax) * (box.maxY - ay)) / (by - ay);
      y = box.maxY;
    } else if ((out & BOTTOM) !== 0) {
      x = ax + ((bx - ax) * (box.minY - ay)) / (by - ay);
      y = box.minY;
    } else if ((out & RIGHT) !== 0) {
      y = ay + ((by - ay) * (box.maxX - ax)) / (bx - ax);
      x = box.maxX;
    } else {
      y = ay + ((by - ay) * (box.minX - ax)) / (bx - ax);
      x = box.minX;
    }
    if (out === c1) {
      ax = x;
      ay = y;
      c1 = outCode(ax, ay, box);
    } else {
      bx = x;
      by = y;
      c2 = outCode(bx, by, box);
    }
  }
  return null;
}

function toCanvasDash(lt: LineType | undefined, scale: number): number[] {
  if (!lt || !lt.pattern || lt.pattern.length === 0) return [];
  const s = Math.max(0.25, scale);
  const dash = lt.pattern.map((v) =>
    Math.abs(v) < 1e-6 ? 1.5 : Math.max(1.0, Math.abs(v) * s)
  );
  if (dash.length % 2 === 1) {
    return [...dash, ...dash];
  }
  return dash;
}

function worldToScreenX(wx: number, centerX: number, width: number, zoom: number): number {
  return width * 0.5 + (wx - centerX) * zoom;
}

function worldToScreenY(wy: number, centerY: number, height: number, zoom: number): number {
  return height * 0.5 - (wy - centerY) * zoom;
}

export function computeViewportBoxes(
  camera: CameraState,
  width: number,
  height: number
): { viewWorld: BoundingBox; clipBox: BoundingBox } {
  const w = Math.max(100, width);
  const h = Math.max(100, height);
  const zoom = Math.max(0.01, Math.min(200, camera.zoom));
  const halfW = (w * 0.5) / zoom;
  const halfH = (h * 0.5) / zoom;
  const viewWorld: BoundingBox = {
    minX: camera.centerX - halfW,
    minY: camera.centerY - halfH,
    maxX: camera.centerX + halfW,
    maxY: camera.centerY + halfH,
  };
  const pad = 8.0 / zoom;
  const clipBox: BoundingBox = {
    minX: viewWorld.minX - pad,
    minY: viewWorld.minY - pad,
    maxX: viewWorld.maxX + pad,
    maxY: viewWorld.maxY + pad,
  };
  return { viewWorld, clipBox };
}

/**
 * Returns chunk keys overlapping `box` when the grid span is reasonable; returns
 * `null` if zoomed far out (> 4096 grid cells) so the caller falls back to the
 * server's populated-chunk index.
 */
export function computeChunkKeysForBox(box: BoundingBox, chunkSize: number): string[] | null {
  const minCx = Math.floor(box.minX / chunkSize);
  const maxCx = Math.floor(box.maxX / chunkSize);
  const minCy = Math.floor(box.minY / chunkSize);
  const maxCy = Math.floor(box.maxY / chunkSize);
  const span = (maxCx - minCx + 1) * (maxCy - minCy + 1);
  if (span > 256 || !Number.isFinite(span)) {
    return null;
  }
  const keys: string[] = [];
  for (let cx = minCx; cx <= maxCx; cx++) {
    for (let cy = minCy; cy <= maxCy; cy++) {
      keys.push(`${cx}:${cy}`);
    }
  }
  return keys;
}

export interface LocalProjectionMeta {
  totalChunks: number;
  hotChunks: number;
  totalLines: number;
  chunkLoadMs: number;
  idbHits: number;
  idbMisses: number;
  idbCached: number;
}

/**
 * Projects world-space chunks cached in IndexedDB into screen-space draw primitives
 * using the same clipping, LOD culling, `.lin` dash resolution, and annotation scaling
 * rules as the Java `ProjectionPipeline`.
 */
export function projectChunksLocally(
  chunks: CachedChunkRecord[],
  camera: CameraState,
  width: number,
  height: number,
  annotationScale: number,
  includeChunkBounds: boolean,
  layers: Layer[],
  linetypes: LineType[],
  meta: LocalProjectionMeta
): ProjectionResponse {
  const t0 = performance.now();
  const w = Math.max(100, width);
  const h = Math.max(100, height);
  const zoom = Math.max(0.01, Math.min(200, camera.zoom));
  const annScale = Math.max(0.1, annotationScale);
  const { viewWorld, clipBox } = computeViewportBoxes(camera, w, h);

  const layerMap = new Map<string, Layer>();
  for (const l of layers) layerMap.set(l.id, l);
  const ltMap = new Map<string, LineType>();
  for (const lt of linetypes) ltMap.set(lt.name.toUpperCase(), lt);

  const dashCache = new Map<string, number[]>();
  const dashScale = Math.max(0.7, Math.min(2.2, zoom * 0.45));

  // Deduplicate entities spanning multiple chunks
  const seenLines = new Set<string>();
  const seenPoints = new Set<string>();
  const seenAnns = new Set<string>();

  const candidateLines: CachedChunkRecord['lines'] = [];
  for (const ch of chunks) {
    for (const line of ch.lines) {
      if (!seenLines.has(line.id)) {
        seenLines.add(line.id);
        candidateLines.push(line);
      }
    }
  }

  const MAX_LINES_PER_FRAME = 18_000;
  const skipStride =
    candidateLines.length > MAX_LINES_PER_FRAME
      ? Math.max(2, Math.floor(candidateLines.length / MAX_LINES_PER_FRAME))
      : 1;

  const lines: ProjectedLine[] = [];
  let clippedOut = 0;
  let subPixelCulled = 0;
  let hiddenByLayer = 0;

  for (let i = 0; i < candidateLines.length; i++) {
    if (skipStride > 1 && (i + 1) % skipStride !== 0) {
      subPixelCulled++;
      continue;
    }
    const line = candidateLines[i];
    const layer = layerMap.get(line.layerId);
    if (layer && !layer.visible) {
      hiddenByLayer++;
      continue;
    }
    const screenLen = Math.hypot((line.x2 - line.x1) * zoom, (line.y2 - line.y1) * zoom);
    if (screenLen < 0.75) {
      subPixelCulled++;
      continue;
    }
    const clipped = clipSegment(line.x1, line.y1, line.x2, line.y2, clipBox);
    if (!clipped) {
      clippedOut++;
      continue;
    }
    const color =
      line.colorOverride && line.colorOverride.toUpperCase() !== 'BYLAYER'
        ? line.colorOverride
        : layer?.color || '#e2e8f0';
    const ltName =
      line.linetype && line.linetype.toUpperCase() !== 'BYLAYER'
        ? line.linetype.toUpperCase()
        : layer?.linetype?.toUpperCase() || 'CONTINUOUS';

    let dash: number[];
    if (zoom < DASH_ZOOM_THRESHOLD) {
      // Collapse dashed patterns to solid strokes when zoomed out
      dash = [];
    } else {
      let cachedDash = dashCache.get(ltName);
      if (!cachedDash) {
        cachedDash = toCanvasDash(ltMap.get(ltName), dashScale);
        dashCache.set(ltName, cachedDash);
      }
      dash = cachedDash;
    }

    lines.push({
      id: line.id,
      sx1: worldToScreenX(clipped[0], camera.centerX, w, zoom),
      sy1: worldToScreenY(clipped[1], camera.centerY, h, zoom),
      sx2: worldToScreenX(clipped[2], camera.centerX, w, zoom),
      sy2: worldToScreenY(clipped[3], camera.centerY, h, zoom),
      color,
      lineweight: line.lineweight > 0 ? line.lineweight : layer?.lineweight || 1.2,
      dash,
      layerId: line.layerId,
      locked: Boolean(layer?.locked),
      source: line.source,
      confidence: line.confidence,
    });
  }

  const points: ProjectedPoint[] = [];
  const annotations: ProjectedAnnotation[] = [];
  const chunkRects: ChunkRect[] = [];

  for (const ch of chunks) {
    if (zoom >= POINT_ZOOM_THRESHOLD) {
      for (const p of ch.points) {
        if (seenPoints.has(p.id)) continue;
        seenPoints.add(p.id);
        const layer = layerMap.get(p.layerId);
        if (layer && !layer.visible) continue;
        if (
          p.x < clipBox.minX ||
          p.x > clipBox.maxX ||
          p.y < clipBox.minY ||
          p.y > clipBox.maxY
        ) {
          continue;
        }
        points.push({
          id: p.id,
          sx: worldToScreenX(p.x, camera.centerX, w, zoom),
          sy: worldToScreenY(p.y, camera.centerY, h, zoom),
          x: p.x,
          y: p.y,
          z: p.z,
          label: p.label,
          color: layer?.color || '#f59e0b',
        });
      }
    }

    for (const a of ch.annotations) {
      if (seenAnns.has(a.id)) continue;
      seenAnns.add(a.id);
      const layer = layerMap.get(a.layerId);
      if (layer && !layer.visible) continue;
      const effectiveWorldHeight = a.baseHeight * annScale;
      const rawFontPx = effectiveWorldHeight * zoom;
      // Hide tiny unreadable text/dimension labels when zoomed far out
      if (rawFontPx < MIN_TEXT_FONT_PX) continue;
      const text =
        a.kind.toUpperCase() === 'DIMENSION' && !a.text
          ? Math.hypot(a.x2 - a.x1, a.y2 - a.y1).toFixed(2)
          : a.text || '';
      annotations.push({
        id: a.id,
        kind: a.kind.toUpperCase() === 'DIMENSION' ? 'DIMENSION' : 'TEXT',
        sx1: worldToScreenX(a.x1, camera.centerX, w, zoom),
        sy1: worldToScreenY(a.y1, camera.centerY, h, zoom),
        sx2: worldToScreenX(a.x2, camera.centerX, w, zoom),
        sy2: worldToScreenY(a.y2, camera.centerY, h, zoom),
        offsetPx: a.offset * zoom,
        text,
        fontSizePx: Math.max(8, Math.min(72, rawFontPx)),
        color: layer?.color || '#38bdf8',
        layerId: a.layerId,
      });
    }

    if (includeChunkBounds) {
      const cs = ch.maxX - ch.minX;
      chunkRects.push({
        key: ch.key,
        sx: worldToScreenX(ch.minX, camera.centerX, w, zoom),
        sy: worldToScreenY(ch.maxY, camera.centerY, h, zoom),
        w: cs * zoom,
        h: cs * zoom,
        visible: true,
      });
    }
  }

  const totalMs = Math.round((performance.now() - t0) * 100) / 100;
  return {
    lines,
    points,
    annotations,
    chunks: chunkRects,
    viewportWorld: viewWorld,
    telemetry: {
      projectionMs: totalMs,
      chunkLoadMs: meta.chunkLoadMs,
      visibleChunks: chunks.length,
      hotChunks: meta.hotChunks,
      totalChunks: meta.totalChunks,
      rawInChunks: candidateLines.length,
      projectedLines: lines.length,
      clippedOut,
      subPixelCulled,
      hiddenByLayer,
      totalLines: meta.totalLines,
      cacheHits: meta.idbHits,
      cacheMisses: meta.idbMisses,
      lodStride: skipStride,
      idbHits: meta.idbHits,
      idbMisses: meta.idbMisses,
      idbCached: meta.idbCached,
    },
  };
}
