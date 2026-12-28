# DraftCore CAD (Java 21 + React/TypeScript)

Single-tool (`LINE`) web-based CAD architecture verifier combining every core design goal from your resume with practical CAD usability upgrades.

## Architecture Verified via the Single `LINE` Tool

| Pillar | Implementation |
| :--- | :--- |
| **Dynamic Tool Manager** | `com.cad.tools.DynamicToolManager` loads `com.cad.plugin.LineToolModule` lazily on demand via a child-first `URLClassLoader` and automatically unloads it after the configurable idle TTL (`10s`–`2m`). |
| **Partial Geometry Loading** | `com.cad.geometry.SpatialChunkStore` partitions world space into `200 × 200` chunks using DDA line traversal and an LRU hot working-set cache so only visible chunks are streamed. |
| **Backend Projection Pipeline** | `com.cad.pipeline.ProjectionPipeline` performs Liang-Barsky viewport clipping, LOD sub-pixel culling, `.lin` dash resolution, and proportional annotation scaling on the Java server. |
| **Modular Dirty-Region Engine** | `com.cad.engine.DirtyRegionEngine` recalculates bounds and local intersections only in modified spatial chunks (`99.7%` saved on a 10,000-line drawing). |
| **Redesigned OSNAP Engine** | `com.cad.engine.OsnapEngine` scans only aperture chunks with strict priority weighting (`ENDPOINT`/`POINT` > `INTERSECTION` > `MIDPOINT` > `PERPENDICULAR` > `NEAREST` > `GRID`). |
| **DXF / `.lin` / Point Files** | `DxfCodec`, `LinParser`, and `PointFileParser` provide cross-vendor ASCII DXF import/export, custom `.lin` dash patterns, and CSV/XYZ/TXT survey point import. |
| **Scale-Aware Annotations** | Text and linear dimensions scale proportionally with the selected annotation scale (`1:0.5` to `1:10`). |
| **AI Sketch-to-CAD (2a)** | Pure-Java `OfflineJavaCvDetector` (Sobel + Gradient-Aligned Hough + collinear merge + optional orthogonalize + corner snapping) emits structured `LINE` tool invocations, plus a pluggable `VisionLlmSketchDetector` hook (`VISION_LLM_API_KEY`, `VISION_LLM_ENDPOINT`). |
| **CAD Essentials & Stress Test (3b, 3c)** | Undo/Redo command stack, Layers, Properties editor, interactive CLI (`LINE`, `UNDO`, `REDO`, `ZOOM E`, `STRESS 25000`, `LOAD`, `UNLOAD`, `TTL <sec>`, `@dx,dy`, `@len<deg`), and 10k–50k line stress generator. |

## Running Locally

### 1. Start the Java 21 Backend (zero external dependencies)
```bash
cd backend
mkdir -p out
javac -d out $(find src/main/java -name '*.java')
java -cp out com.cad.server.CadServer
```
Runs on `http://localhost:8080`.

### 2. Run the Architecture Self-Test Suite
```bash
cd backend
mkdir -p out-test
javac -cp out -d out-test $(find src/test/java -name '*.java')
java -cp out:out-test com.cad.CadArchitectureSelfTest
```

### 3. Start the React + TypeScript Frontend
```bash
cd frontend
npm install
npm run dev
```
Runs on `http://localhost:5173` (proxies `/api/*` to `http://localhost:8080`).

## Optional Vision LLM Hook
To enable the pluggable Vision LLM detector adapter later, export:
```bash
export VISION_LLM_API_KEY="your-key"
export VISION_LLM_ENDPOINT="https://your-vision-endpoint"
export VISION_LLM_MODEL="your-model"
```
When unset, the app runs seamlessly offline using `OfflineJavaCvDetector`.
