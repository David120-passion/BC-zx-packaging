@echo off
setlocal
cd /d "%~dp0"
set "PORT=%~1"
if "%PORT%"=="" set "PORT=502"
where java >nul 2>nul
if errorlevel 1 (
    echo 未找到 Java，请先安装 JDK 21 并配置到 PATH。
    pause
    exit /b 1
)
if not exist bin mkdir bin
javac -encoding UTF-8 -d bin VirtualPlc.java
if errorlevel 1 (
    echo 虚拟 PLC 编译失败。
    pause
    exit /b 1
)
java -cp bin VirtualPlc --port %PORT%
if errorlevel 1 pause
