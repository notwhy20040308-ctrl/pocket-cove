@echo off
setlocal
set "APM_ROOT=%~dp0"
if "%APM_ROOT:~-1%"=="\" set "APM_ROOT=%APM_ROOT:~0,-1%"
pushd "%APM_ROOT%" >nul
if not defined PYTHON set "PYTHON=python"
"%PYTHON%" -B -X utf8 tools\workbench.py %*
set "RC=%errorlevel%"
popd >nul
exit /b %RC%
