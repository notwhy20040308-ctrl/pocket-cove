@echo off
setlocal
chcp 65001 >nul
title Codex Bridge Launcher (Pocket Cove)
where node.exe >nul 2>nul
if errorlevel 1 (
  echo [ERROR] Node.js 22.13+ is required. Please install Node.js LTS from https://nodejs.org/
  echo [错误] 未检测到 Node.js，请先安装 Node.js 22.13+：https://nodejs.org/
  if "%~1"=="" pause
  exit /b 1
)
where python.exe >nul 2>nul
if errorlevel 1 (
  echo [ERROR] Python 3 is required for the Windows Codex Desktop bridge launcher.
  echo [错误] 未检测到 Python 3，请先安装 Python 3（winget install -e --id Python.Python.3.12）。
  if "%~1"=="" pause
  exit /b 1
)
echo Configuring Codex Desktop Bridge ^& wiring gateway.json...
echo 正在自动配置 Codex 桌面桥接并打通 gateway.json...
python.exe -B -X utf8 "%~dp0gateway\tools\setup\start_codex_bridge.py" %*
set "BRIDGE_RC=%errorlevel%"
if not "%BRIDGE_RC%"=="0" (
  echo.
  if "%~1"=="" pause
  exit /b %BRIDGE_RC%
)
if "%~1"=="" timeout /t 3 >nul
exit /b 0
