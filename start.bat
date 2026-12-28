@echo off
title DraftCore CAD Launcher
echo ============================================
echo   DraftCore CAD (Java 21 + React/TypeScript)
echo ============================================

cd /d "%~dp0"

echo [1/3] Compiling Java 21 backend...
if not exist "backend\out" mkdir "backend\out"
pushd backend
powershell -NoProfile -Command "$base = (Get-Location).Path; Get-ChildItem -Recurse -Filter *.java src\main\java | ForEach-Object { '\"' + $_.FullName.Substring($base.Length + 1).Replace('\','/') + '\"' } | Set-Content -Encoding ASCII out\sources.txt"
if errorlevel 1 (
    popd
    echo ERROR: Could not list Java source files.
    pause
    exit /b 1
)
javac -encoding UTF-8 -d out @out\sources.txt
if errorlevel 1 (
    popd
    echo ERROR: Java compilation failed. Make sure JDK 21+ is installed and on PATH.
    pause
    exit /b 1
)
del out\sources.txt 2>nul
popd

echo [2/3] Installing frontend dependencies (if needed)...
if not exist "frontend\node_modules" (
    pushd frontend
    call npm install
    if errorlevel 1 (
        popd
        echo ERROR: npm install failed. Make sure Node.js 20+ is installed and on PATH.
        pause
        exit /b 1
    )
    popd
)

echo [3/3] Starting backend (:8080) and frontend (:5173)...
start "DraftCore CAD Backend (Java 21)" /D "%~dp0backend" cmd /k "java -cp out com.cad.server.CadServer"
start "DraftCore CAD Frontend (Vite)" /D "%~dp0frontend" cmd /k "npm run dev -- --open"

echo.
echo Both servers started! Your browser should open http://localhost:5173 shortly.
echo Close the two server windows when you are done.
