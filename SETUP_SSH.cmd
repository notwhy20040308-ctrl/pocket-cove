@echo off
setlocal
chcp 65001 >nul
title Pocket Cove - OpenSSH
if /i "%~1"=="--check" goto check
if not "%~1"=="" exit /b 2
node.exe "%~dp0gateway\tools\setup\ssh-setup.mjs" --settings
set "result=%errorlevel%"
pause
exit /b %result%
:check
node.exe "%~dp0gateway\tools\setup\ssh-setup.mjs" --check
exit /b %errorlevel%
