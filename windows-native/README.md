# AngiTQ工具箱 Windows 原生版 v3.0.2 (.NET 11 NativeAOT + Avalonia + C++ Core)

本目录AngiTQ工具箱 Windows 端从 Kotlin/JVM 迁移至 **原生编译 (.NET 11 NativeAOT) + Avalonia 12 LiquidGlass UI + 原生 C++ 核心 (`angitq-core.dll`)** 的全新 v3.0.2 架构，专为 **Windows x64** 与 **Windows ARM64（骁龙 Snapdragon X 等设备）** 打造：

- **毫秒级冷启动（~0.2s–0.4s）**：彻底告别 JVM 启动、类加载、JIT 预热开销，ARM64 端提升最显著。
- **零反射 / 100% NativeAOT**：全量采用 `[LibraryImport]` P/Invoke、`[UnmanagedCallersOnly]` 回调跳板、`[JsonSerializable]` 源生成 JSON 及 Avalonia 编译期绑定 (`x:DataType`)。
- **复用 C++ 顶配原生内核 (`angitq-core.dll`)**：内置 7-Zip 26.06（x64 MASM 汇编 / ARM64 NEON+Crypto 硬件加速）、bit7z 4.1.0、UnRAR 7.30 Final、0% 极速密码预检与 Win32 HiDPI / 回收站 / 注册表调用。
- **全功能完整同步**：文件管理与双主题 LiquidGlass 界面、压缩/解压/多卷/预览/魔数检测、7 大高级工具（图种伪装、4 种无损图片混淆、两阶段批量重命名+撤销、B站缓存无损合并、EzConvert、EXIF 隐私清理、魔数检测）、Windows 已装软件管理与 Android APK AXML 解析器。

## 本地构建步骤 (Windows x64 / ARM64)

```powershell
# 1. 编译纯 C ABI 原生引擎 angitq-core.dll（无需 JDK）
cmake -S native -B native/build-v3 -A x64 -DBUILD_JNI_BRIDGE=OFF   # ARM64 请使用 -A ARM64
cmake --build native/build-v3 --config Release --parallel --target angitq-core AngiTQSetup AngiTQPacker

# 2. 运行核心单元测试
dotnet test windows-native/AngiTQToolbox.sln -c Release

# 3. 发布 NativeAOT 原生可执行文件（零 .NET 运行时依赖）
dotnet publish windows-native/src/AngiTQToolbox.Desktop/AngiTQToolbox.Desktop.csproj -c Release -r win-x64 /p:PublishAot=true -o dist-v3-x64
Copy-Item native/build-v3/Release/angitq-core.dll dist-v3-x64/
```

## 启用 GitHub Actions 自动发布 v3.0.2

将仓库中的 `github-workflow-template/build-windows-v3-avalonia.yml` 复制到 `.github/workflows/build-windows-v3-avalonia.yml`，然后推送 `v3.0.2` 标签或在 Actions 页面手动触发即可自动产出 x64 & ARM64 原生安装版与绿色便携版。
