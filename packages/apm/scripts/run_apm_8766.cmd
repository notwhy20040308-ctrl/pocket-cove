@echo off
setlocal
for %%I in ("%~dp0..") do set "APM_ROOT=%%~fI"
pushd "%APM_ROOT%" >nul
if not defined PYTHON set "PYTHON=python"
if not defined APM_LEDGER_ROOT set "APM_LEDGER_ROOT=%APM_ROOT%\var\ledger"
if not exist "%APM_LEDGER_ROOT%" mkdir "%APM_LEDGER_ROOT%"
if not defined APM_RUNTIME_BUS_CONFIG if defined AGENT_POCKET_CONFIG set "APM_RUNTIME_BUS_CONFIG=%AGENT_POCKET_CONFIG%"
if not defined APM_RUNTIME_BUS_CONFIG if exist "%USERPROFILE%\.agent-pocket\gateway.json" set "APM_RUNTIME_BUS_CONFIG=%USERPROFILE%\.agent-pocket\gateway.json"
if not defined APM_PORT set "APM_PORT=8766"
"%PYTHON%" -B -X utf8 -m apm.service --root "%APM_LEDGER_ROOT%" --port %APM_PORT% >> "%APM_LEDGER_ROOT%\apm-service.log" 2>&1
set "RC=%errorlevel%"
popd >nul
exit /b %RC%
