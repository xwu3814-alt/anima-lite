@echo off
chcp 65001 >nul
setlocal
if not exist build\animlite\Main.class (
  echo 还没编译，先运行 build.bat
  exit /b 1
)
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp build animlite.Main --online %*
if errorlevel 1 pause
endlocal
