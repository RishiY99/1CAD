#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

echo "[1/3] Compiling Java 21 backend..."
mkdir -p backend/out
javac -d backend/out $(find backend/src/main/java -name '*.java')

echo "[2/3] Installing frontend dependencies (if needed)..."
if [ ! -d "frontend/node_modules" ]; then
  (cd frontend && npm install)
fi

echo "[3/3] Starting Java backend (:8080) and Vite frontend (:5173)..."
(cd backend && java -cp out com.cad.server.CadServer) &
BACK_PID=$!

trap 'kill "$BACK_PID" 2>/dev/null || true' EXIT

(cd frontend && npm run dev -- --open)
