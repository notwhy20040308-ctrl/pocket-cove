@echo off
setlocal
set "APM_ROOT=%~dp0"
if "%APM_ROOT:~-1%"=="\" set "APM_ROOT=%APM_ROOT:~0,-1%"
pushd "%APM_ROOT%" >nul
if not defined PYTHON set "PYTHON=python"
if not defined APM_LEDGER_ROOT set "APM_LEDGER_ROOT=%APM_ROOT%\var\ledger"
if defined APM_CONNECTION (
  "%PYTHON%" -B -X utf8 -m apm.manage --connection "%APM_CONNECTION%" %*
) else if exist "%APM_LEDGER_ROOT%\connection.json" (
  "%PYTHON%" -B -X utf8 -m apm.manage --connection "%APM_LEDGER_ROOT%\connection.json" %*
) else (
  "%PYTHON%" -B -X utf8 -m apm.manage %*
)
set "RC=%errorlevel%"
popd >nul
exit /b %RC%
