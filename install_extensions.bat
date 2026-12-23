@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
if "%~1"=="" (
  node tools\setup_extensions.js --check
  pause
) else (
  node tools\setup_extensions.js %*
)
endlocal
