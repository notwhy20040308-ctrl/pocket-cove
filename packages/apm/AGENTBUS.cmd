@echo off
setlocal
set "APM_ROOT=%~dp0"
if "%APM_ROOT:~-1%"=="\" set "APM_ROOT=%APM_ROOT:~0,-1%"
pushd "%APM_ROOT%" >nul
if not defined PYTHON set "PYTHON=python"
if not defined AGENTBUS_CONFIG if defined AGENT_POCKET_CONFIG set "AGENTBUS_CONFIG=%AGENT_POCKET_CONFIG%"
if not defined AGENTBUS_CONFIG if exist "%USERPROFILE%\.agent-pocket\gateway.json" set "AGENTBUS_CONFIG=%USERPROFILE%\.agent-pocket\gateway.json"
"%PYTHON%" -B -X utf8 -m apm.agent_cli %*
set "RC=%errorlevel%"
popd >nul
exit /b %RC%
