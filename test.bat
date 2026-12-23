@echo off
chcp 65001 >nul
setlocal
if not exist build mkdir build
if not exist out mkdir out
echo [1/2] Compiling (Main + TestAll + all dependencies)...
javac -encoding UTF-8 -sourcepath src -d build src\animlite\Main.java src\animlite\TestAll.java
if errorlevel 1 (
  echo [FAIL] Compile failed. Read the javac errors above.
  exit /b 1
)
echo [2/2] Running module tests (offline; LLM uses a local mock)...
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp build animlite.TestAll > out\test-report.txt 2>&1
set TEST_RESULT=%ERRORLEVEL%
type out\test-report.txt
if not "%TEST_RESULT%"=="0" (
  echo [FAIL] Some tests failed. Read the [FAIL] lines above. Report saved to out\test-report.txt
  exit /b 1
)
echo [OK] All module tests passed. Report saved to out\test-report.txt
endlocal
