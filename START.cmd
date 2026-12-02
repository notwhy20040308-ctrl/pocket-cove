@echo off
setlocal
chcp 65001 >nul
if /i "%~1"=="--sentinel" goto sentinel
title Pocket Cove Gateway
where node.exe >nul 2>nul
if errorlevel 1 goto missing_node
node.exe -e "const [maj,min]=process.versions.node.split('.').map(Number); if(maj<22||(maj===22&&min<13)){console.error('Pocket Cove Gateway requires Node.js 22.13.0+ (detected '+process.version+').'); console.error('需要 Node.js 22.13.0+（当前版本 '+process.version+'）。'); process.exit(1);}"
if errorlevel 1 goto old_node
echo Starting Pocket Cove Gateway ^& Local Config UI...
if "%~1"=="" goto run_open
node.exe "%~dp0gateway\tools\setup\up.mjs" --desktop-shortcut %*
exit /b %errorlevel%
:run_open
node.exe "%~dp0gateway\tools\setup\up.mjs" --open --restart --desktop-shortcut
set "result=%errorlevel%"
pause
exit /b %result%
:sentinel
where node.exe >nul 2>nul
if errorlevel 1 goto missing_node
node.exe -e "const [maj,min]=process.versions.node.split('.').map(Number); if(maj<22||(maj===22&&min<13)){console.error('Pocket Cove Gateway requires Node.js 22.13.0+ (detected '+process.version+').'); console.error('需要 Node.js 22.13.0+（当前版本 '+process.version+'）。'); process.exit(1);}"
if errorlevel 1 goto old_node
node.exe "%~dp0gateway\tools\upstream-sentinel.mjs" %*
exit /b %errorlevel%
:missing_node
echo.
echo Pocket Cove Gateway requires Node.js ^>= 22.13.0 (built-in node:sqlite).
echo 未检测到 Node.js，Pocket Cove Gateway 需要 Node.js ^>= 22.13.0（内置 node:sqlite）。
goto offer_node_install
:old_node
echo.
echo Pocket Cove Gateway requires Node.js ^>= 22.13.0 (built-in node:sqlite).
echo 当前 Node.js 版本过低，Pocket Cove Gateway 需要 Node.js ^>= 22.13.0。
goto offer_node_install
:offer_node_install
if not "%~1"=="" goto manual_node_help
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
echo.
echo Node.js LTS installation completed. Please close this window and re-open START.cmd.
echo Node.js LTS 安装已完成，请关闭当前窗口后重新运行 START.cmd。
pause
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
