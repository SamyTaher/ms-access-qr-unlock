@echo off
chcp 65001 >nul
title MS Access QR Unlock Bridge
cd /d "%~dp0"

where python >nul 2>nul
if %errorlevel% neq 0 (
    echo [ERROR] Python 3 is not installed or not in PATH.
    echo Please install Python 3 from https://www.python.org/downloads/
    pause
    exit /b 1
)

echo Starting MS Access QR Unlock Bridge...
echo Admin page: http://127.0.0.1:8765/admin
python qr_bridge_server.py --port 8765
pause
