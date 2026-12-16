@echo off
setlocal
chcp 65001 >nul
if /i not "%~1"=="--sentinel" title Pocket Cove Gateway

call :resolve_node
if defined NODE_EXE goto dispatch
if defined NODE_TOO_OLD goto old_node
goto missing_node

:resolve_node
set "NODE_EXE="
set "NODE_TOO_OLD="
if exist "%~dp0runtime\node.exe" call :check_node_exe "%~dp0runtime\node.exe"
if defined NODE_EXE exit /b 0
for /f "delims=" %%I in ('where node.exe 2^>nul') do call :check_node_exe "%%~I"
if defined NODE_EXE exit /b 0
if defined ProgramFiles if exist "%ProgramFiles%\nodejs\node.exe" call :check_node_exe "%ProgramFiles%\nodejs\node.exe"
if defined NODE_EXE exit /b 0
if defined LocalAppData if exist "%LocalAppData%\Programs\nodejs\node.exe" call :check_node_exe "%LocalAppData%\Programs\nodejs\node.exe"
exit /b 0

:check_node_exe
if defined NODE_EXE exit /b 0
set "CANDIDATE=%~1"
if not exist "%CANDIDATE%" exit /b 1
"%CANDIDATE%" -e "const [maj,min]=(process.versions.node||'').split('.').map(Number); process.exit(maj>22||(maj===22&&min>=13)?0:42)" >nul 2>nul
set "CHECK_RC=%errorlevel%"
if "%CHECK_RC%"=="0" (
  set "NODE_EXE=%CANDIDATE%"
  exit /b 0
)
if "%CHECK_RC%"=="42" set "NODE_TOO_OLD=1"
exit /b 1

:dispatch
if /i "%~1"=="--update" goto run_update
if /i "%~1"=="--sentinel" goto run_sentinel
if /i "%~1"=="--codex" goto run_codex
if "%~1"=="" goto run_open
if /i "%~1"=="--setup" goto run_open
echo Starting Pocket Cove Gateway ^& Local Config UI...
"%NODE_EXE%" "%~dp0gateway\tools\setup\up.mjs" --desktop-shortcut %*
exit /b %errorlevel%

:run_open
echo Starting Pocket Cove Gateway ^& Local Config UI...
"%NODE_EXE%" "%~dp0gateway\tools\setup\up.mjs" --open --restart --desktop-shortcut
set "result=%errorlevel%"
if not "%result%"=="0" goto run_failed
echo.
echo Gateway running in background. Closing this window in 3s...
echo 网关已在后台运行，3 秒后自动关闭本窗口...
timeout /t 3 /nobreak >nul 2>nul
exit /b 0

:run_failed
echo.
if "%~1"=="" pause
exit /b %result%

:run_update
echo Checking and applying Pocket Cove Gateway lightweight update...
"%NODE_EXE%" "%~dp0gateway\tools\setup\lite-update.mjs" %*
exit /b %errorlevel%

:run_sentinel
"%NODE_EXE%" "%~dp0gateway\tools\upstream-sentinel.mjs" %*
exit /b %errorlevel%

:run_codex
if not "%~2"=="" (
  "%NODE_EXE%" "%~dp0gateway\tools\setup\desktop-entry.mjs" open %2
  exit /b %errorlevel%
)
if defined AGENT_POCKET_CONFIG (
  "%NODE_EXE%" "%~dp0gateway\tools\setup\desktop-entry.mjs" open "%AGENT_POCKET_CONFIG%"
  exit /b %errorlevel%
)
"%NODE_EXE%" "%~dp0gateway\tools\setup\desktop-entry.mjs" open
exit /b %errorlevel%

:missing_node
echo.
echo Pocket Cove Gateway requires Node.js 22.13+ (built-in node:sqlite).
echo 未检测到 Node.js，Pocket Cove Gateway 需要 Node.js 22.13+（内置 node:sqlite）。
goto offer_node_install

:old_node
echo.
echo Pocket Cove Gateway requires Node.js 22.13+ (built-in node:sqlite).
echo 当前 Node.js 版本过低，Pocket Cove Gateway 需要 Node.js 22.13+。
goto offer_node_install

:offer_node_install
if not "%~1"=="" if /i not "%~1"=="--setup" goto manual_node_help
where winget.exe >nul 2>nul
if errorlevel 1 goto manual_node_help
echo.
echo Install/upgrade Node.js LTS automatically via winget? [Y/N]
echo 是否使用 Windows 自带的 winget 自动安装 Node.js LTS？[Y/N]
choice /c YN /n /m "Select [Y/N]: "
if errorlevel 2 goto manual_node_help
echo.
echo Installing Node.js LTS via winget... / 正在通过 winget 安装 Node.js LTS...
winget.exe install -e --id OpenJS.NodeJS.LTS --accept-package-agreements --accept-source-agreements
if errorlevel 1 goto winget_failed
call :resolve_node
if defined NODE_EXE (
  echo.
  echo Node.js LTS installed. Continuing gateway launch...
  echo Node.js LTS 安装完成，正在继续启动网关...
  goto dispatch
)
echo.
echo Node.js LTS installation completed. Please close this window and re-open START.cmd.
echo Node.js LTS 安装已完成，请关闭当前窗口后重新运行 START.cmd。
if "%~1"=="" pause
exit /b 0

:winget_failed
echo.
echo Automatic winget installation did not complete. / winget 自动安装未能完成。
goto manual_node_help

:manual_node_help
echo.
echo Install or upgrade Node.js 22.13+ from https://nodejs.org/ and run START.cmd again.
echo 请前往 https://nodejs.org/ 下载安装 Node.js 22.13 或更高版本，再重新运行 START.cmd。
if "%~1"=="" pause
exit /b 1
