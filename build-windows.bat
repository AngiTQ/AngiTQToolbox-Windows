@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul
echo ========================================================
echo   AngiTQ工具箱 v3.0.2 Windows 原生构建脚本 (.NET 11 NativeAOT)
echo ========================================================

set ARCH=x64
set RID=win-x64
if /I "%1"=="arm64" (
    set ARCH=ARM64
    set RID=win-arm64
)

where cmake >nul 2>nul
if errorlevel 1 (
    echo [错误] 未检测到 cmake，请安装 CMake 3.22+ 并加入 PATH。
    exit /b 1
)
where dotnet >nul 2>nul
if errorlevel 1 (
    echo [错误] 未检测到 .NET 11 SDK，请安装 .NET 11 SDK 并加入 PATH。
    exit /b 1
)

echo [1/4] 编译原生 C++ 内核 angitq-core.dll 与安装器 (%ARCH%)...
cmake -S native -B native\build-v3 -A %ARCH%
if errorlevel 1 exit /b 1
cmake --build native\build-v3 --config Release --parallel --target angitq-core AngiTQSetup AngiTQPacker
if errorlevel 1 exit /b 1

echo [2/4] 运行 .NET 11 核心单元测试...
dotnet test windows-native\AngiTQToolbox.sln -c Release
if errorlevel 1 exit /b 1

echo [3/4] 发布 .NET 11 NativeAOT 桌面应用 (%RID%)...
set OUT_DIR=dist-v3-%RID%
dotnet publish windows-native\src\AngiTQToolbox.Desktop\AngiTQToolbox.Desktop.csproj -c Release -r %RID% /p:PublishAot=true -o %OUT_DIR%
if errorlevel 1 exit /b 1
copy /Y native\build-v3\Release\angitq-core.dll %OUT_DIR%\angitq-core.dll
if errorlevel 1 exit /b 1

echo [4/4] 打包液态玻璃单文件安装程序...
native\build-v3\Release\AngiTQPacker.exe native\build-v3\Release\AngiTQSetup.exe %CD%\%OUT_DIR% %CD%\AngiTQToolbox-3.0.2-%RID%.exe
if errorlevel 1 exit /b 1
%CD%\AngiTQToolbox-3.0.2-%RID%.exe --verify-payload
if errorlevel 1 exit /b 1

echo.
echo [完成] 构建成功！
echo   - 免安装便携目录: %OUT_DIR%\AngiTQToolbox.exe
echo   - 单文件安装程序: AngiTQToolbox-3.0.2-%RID%.exe
endlocal
