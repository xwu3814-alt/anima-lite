@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
if "%ANIMA_ROOT%"=="" set ANIMA_ROOT=D:\AI\Anima
echo [..] 从 Anima 角色库导出快照 ...
node tools\sync_anima_library.js --anima="%ANIMA_ROOT%" --out="data\library"
if errorlevel 1 (
  echo [FAIL] 导出失败：检查 Anima 目录（ANIMA_ROOT=%ANIMA_ROOT%）和 Node.js 是否可用
  exit /b 1
)
echo [OK] 已更新 data\library\characters.json（只读角色库快照）
endlocal
