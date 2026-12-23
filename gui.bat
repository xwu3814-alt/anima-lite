@echo off
chcp 65001 >nul
setlocal
if not exist build\animlite\Main.class (
  echo 还没编译，先运行 build.bat
  exit /b 1
)
rem javaw 启动不带控制台窗口，日常双击这个更方便
start "" javaw -Dfile.encoding=UTF-8 -cp build animlite.Main --gui
endlocal
