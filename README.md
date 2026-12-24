# AngiTQ工具箱 Windows 原生版 v3.0.1 (.NET 9 NativeAOT + Avalonia + C++ Core)

AngiTQ工具箱桌面端 v3.0.1 全面采用 **C# (.NET 9 NativeAOT) + Avalonia 11 LiquidGlass UI + 原生 C++ 内核 (`angitq-core.dll`)** 架构，零 JVM 依赖、原生机器码直出，完美支持 **Windows x64** 与 **Windows ARM64（骁龙 Snapdragon X 等设备）**，实现 ~0.2s–0.4s 毫秒级冷启动。

## 仓库结构

- `native/` — 纯 C ABI 原生引擎 `angitq-core.dll`（集成 7-Zip 26.06 x64 MASM / ARM64 NEON+Crypto、bit7z 4.1.0、UnRAR 7.30 Final、64 位零拷贝多卷流与 Win32 接口）及 `AngiTQSetup` / `AngiTQPacker` 液态玻璃中文安装器。
- `windows-native/` — `.NET 9 NativeAOT` 解决方案：
  - `src/AngiTQToolbox.Core/` — 零反射 P/Invoke 桥接、压缩解压引擎、魔数检测与 8 大高级工具核心与缩略图缓存引擎。
  - `src/AngiTQToolbox.Desktop/` — Avalonia 11 LiquidGlass 浅色/深邃暗夜双主题桌面 UI。
  - `tests/AngiTQToolbox.Core.Tests/` — xUnit 核心单元测试套件。
- `.github/workflows/build-windows-v3-avalonia.yml` — Windows x64 与 Windows ARM64 全自动 NativeAOT 构建与发布工作流。

## 核心功能

- **极速文件与压缩管理**：7Z / ZIP（含 `.zip.001` 与 `.z01/.zip`）/ RAR5 / TAR / GZ / BZ2 / XZ / WIM / ISO 等数十种格式，支持多卷、AES-256 加密、0% 极速密码预检、加密密码本、零解压目录预览与文件头魔数防伪装检测。
- **8 大原生高级工具**：批量压缩引擎、图种/视频种伪装与还原、4 种像素级无损图片混淆（与 Android 端 100% 互通）、两阶段防冲突批量重命名（支持一键撤销）、B 站 `.m4s` 缓存无损合并、EzConvert 多媒体格式转换、JPEG EXIF/GPS 隐私无损清理、二进制文件魔数深度检测。
- **应用管理与 APK 解析**：Win32 Registry 极速扫描 Windows 已装软件 + Android APK 二进制清单（AXML）与图标解析。

## 本地构建

```powershell
# Windows x64 一键构建（需 Visual Studio C++ 构建工具、CMake 3.22+、.NET 9 SDK）
.\build-windows.bat

# Windows ARM64 原生一键构建
.\build-windows.bat arm64
```

## 下载正式版

前往 [GitHub Releases](https://github.com/AngiTQ/AngiTQToolbox-Windows/releases) 下载对应架构的液态玻璃安装版（`.exe`）或绿色便携版（`.zip`）。
