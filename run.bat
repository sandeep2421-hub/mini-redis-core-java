@echo off
setlocal EnableDelayedExpansion

set "JAVA_EXE=java"
set "JAVAC_EXE=javac"

where java >nul 2>nul
if errorlevel 1 (
    if exist "C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot\bin\java.exe" (
        set "JAVA_EXE=C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot\bin\java.exe"
        set "JAVAC_EXE=C:\Program Files\Eclipse Adoptium\jdk-17.0.21.10002-hotspot\bin\javac.exe"
    ) else (
        echo [Error] Java JDK 17 not found on PATH. Please install JDK 17 or add it to PATH.
        exit /b 1
    )
)

if not exist target\classes mkdir target\classes
if exist target\sources.txt del target\sources.txt
for /r src\main\java %%f in (*.java) do (
    set "SRC_PATH=%%f"
    set "SRC_PATH=!SRC_PATH:\=/!"
    echo "!SRC_PATH!">> target\sources.txt
)
"%JAVAC_EXE%" -encoding UTF-8 -d target\classes @target\sources.txt
set "COMPILE_ERR=%ERRORLEVEL%"
if exist target\sources.txt del target\sources.txt
if not "%COMPILE_ERR%"=="0" (
    echo [Error] Compilation failed.
    exit /b %COMPILE_ERR%
)

if /i "%~1"=="client" (
    "%JAVA_EXE%" -cp target\classes com.miniredis.client.RedisClient localhost 6379
    exit /b %ERRORLEVEL%
)

set "TCP_PORT=6379"
set "CAPACITY=100"
set "HTTP_PORT=8080"
if not "%~1"=="" set "TCP_PORT=%~1"
if not "%~2"=="" set "CAPACITY=%~2"
if not "%~3"=="" set "HTTP_PORT=%~3"

echo ========================================================
echo  Mini-Redis Starting...
echo  Web Dashboard : http://localhost:%HTTP_PORT%
echo  TCP Port      : %TCP_PORT%  ^(Capacity: %CAPACITY%^)
echo  Press Ctrl+C to stop.
echo ========================================================

if not "%NO_BROWSER%"=="1" (
    start /b cmd /c "timeout /t 2 /nobreak >nul & start "" http://localhost:%HTTP_PORT%"
)

"%JAVA_EXE%" -cp target\classes com.miniredis.server.RedisServer %TCP_PORT% %CAPACITY% %HTTP_PORT%
