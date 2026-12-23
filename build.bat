@echo off
chcp 65001 >nul
setlocal
if not exist build mkdir build
:: 只编译入口类，javac 会沿 -sourcepath 自动把依赖的类一起编译
javac -encoding UTF-8 -sourcepath src -d build src\animlite\Main.java
if errorlevel 1 (
  echo [FAIL] 编译失败，请检查上面的错误信息
  exit /b 1
)
echo [OK] 编译完成，class 文件在 build 目录
endlocal
