@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul

echo ========================================================
echo   AngiTQToolbox Windows 一键构建脚本 (.dll + .exe)
echo ========================================================

where cmake >nul 2>nul
if errorlevel 1 (
    echo [错误] 未检测到 cmake，请安装 CMake 3.22+ 并加入 PATH。
    exit /b 1
)

if "%JAVA_HOME%"=="" (
    echo [提示] 未设置 JAVA_HOME，请确保已安装 JDK 21+ 并配置 JAVA_HOME。
)

echo [1/4] 使用 CMake + MSVC 编译原生引擎 unrar-jni.dll (7-Zip 26.06 + bit7z 4.1.0 + UnRAR 7.30)...
cmake -S native -B native\build -A x64
if errorlevel 1 exit /b 1
cmake --build native\build --config Release --parallel
if errorlevel 1 exit /b 1

echo [2/4] 复制 unrar-jni.dll 到桌面打包资源目录...
if not exist desktop\resources\windows-x64 mkdir desktop\resources\windows-x64
copy /Y native\build\Release\unrar-jni.dll desktop\resources\windows-x64\unrar-jni.dll
if errorlevel 1 exit /b 1

echo [3/4] 运行核心单元测试...
call gradlew.bat :core:test
if errorlevel 1 exit /b 1

echo [4/4] 打包 Windows 便携版 (.exe) 与安装程序...
call gradlew.bat :desktop:createDistributable :desktop:packageExe
if errorlevel 1 exit /b 1

echo.
echo [完成] 构建成功！产物位置：
echo   - 免安装便携版: desktop\build\compose\binaries\main\app\AngiTQToolbox\AngiTQToolbox.exe
echo   - Windows 安装包: desktop\build\compose\binaries\main\exe\
endlocal
