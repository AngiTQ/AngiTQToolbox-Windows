# AngiTQ工具箱 Windows 原生端源码说明 (v3.0.2)

本目录为 **AngiTQ工具箱 Windows 原生版 v3.0.2** 的 `.NET 11 NativeAOT + Avalonia 12.2` 解决方案，配合仓库根目录 `native/` 下的 C++ 原生引擎 `angitq-core.dll`，原生支持 **Windows x64** 与 **Windows ARM64**。

## 架构特点
- **100% NativeAOT / 零反射**：全量采用 `[LibraryImport]` P/Invoke、`[UnmanagedCallersOnly]` 回调跳板、`[JsonSerializable]` 源生成序列化及 Avalonia 12 编译期绑定（`AvaloniaUseCompiledBindingsByDefault`）。
- **Avalonia 12.2 LiquidGlass**：对齐 `SkiaSharp 3.119.4`，支持浅色/深邃暗夜双主题与原生 GPU 加速 `BackdropEffect` 毛玻璃浮层。
- **原生 C++ 引擎 (`angitq-core.dll`)**：集成 7-Zip 26.06（x64 MASM / ARM64 NEON+Crypto）、bit7z 4.1.0、UnRAR 7.30 Final 与 64 位流式多卷读取。
- **功能全同步**：文件管理（含 Android 100% 同款粘贴/解压冲突弹窗、触屏滑动多选、大文本/Hex 分页编辑器）、多卷流式解压与定向提取、12 大原生高级工具、应用管理中心与 APK AXML 解析。

## 手动分步构建 (Windows x64 / ARM64)

```powershell
# 1. 编译纯 C ABI 原生引擎 angitq-core.dll 与安装器
cmake -S native -B native/build-v3 -A x64   # ARM64 请使用 -A ARM64
cmake --build native/build-v3 --config Release --parallel --target angitq-core AngiTQSetup AngiTQPacker

# 2. 运行 .NET 11 核心单元测试
dotnet test windows-native/AngiTQToolbox.sln -c Release

# 3. 发布 .NET 11 NativeAOT 原生可执行文件（零运行时依赖）
dotnet publish windows-native/src/AngiTQToolbox.Desktop/AngiTQToolbox.Desktop.csproj `
  -c Release -r win-x64 /p:PublishAot=true -o dist-v3-x64
Copy-Item native/build-v3/Release/angitq-core.dll dist-v3-x64/
```

## GitHub Actions 自动构建与发布
仓库已配置 `.github/workflows/build-windows-v3-avalonia.yml`，推送 `v3.*` 标签或在 GitHub Actions 页面手动触发 `workflow_dispatch` 即可自动构建并发布 Windows x64 与 ARM64 安装版及便携版。
