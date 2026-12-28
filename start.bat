@echo off
title DraftCore CAD Launcher
echo ============================================
echo   DraftCore CAD (Java 21 + React/TypeScript)
echo ============================================

cd /d "%~dp0"

echo [1/3] Compiling Java 21 backend...
if not exist "backend\out" mkdir "backend\out"
dir /s /b backend\src\main\java\*.java > "%TEMP%\cad_sources.txt"
javac -d backend\out @"%TEMP%\cad_sources.txt"
if errorlevel 1 (
    echo ERROR: Java compilation failed. Make sure JDK 21+ is installed and on PATH.
    pause
    exit /b 1
)
del "%TEMP%\cad_sources.txt" 2>nul

echo [2/3] Installing frontend dependencies (if needed)...
if not exist "frontend\node_modules" (
    pushd frontend
    call npm install
    popd
)

echo [3/3] Starting backend (:8080) and frontend (:5173)...
start "DraftCore CAD Backend (Java 21)" cmd /k "cd /d %~dp0backend && java -cp out com.cad.server.CadServer"
start "DraftCore CAD Frontend (Vite)" cmd /k "cd /d %~dp0frontend && npm run dev -- --open"

echo.
echo Both servers started! Your browser should open http://localhost:5173 shortly.
echo Close the two server windows when you are done.
