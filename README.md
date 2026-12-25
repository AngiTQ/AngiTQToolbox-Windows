# AngiTQ工具箱 Windows 原生版 v3.0.2

[![Platform](https://img.shields.io/badge/Platform-Windows%20x64%20%7C%20ARM64-0078D6?style=flat-square)](https://github.com/AngiTQ/AngiTQToolbox-Windows/releases)
[![Runtime](https://img.shields.io/badge/.NET-11%20NativeAOT-512BD4?style=flat-square)](https://dotnet.microsoft.com/)
[![UI](https://img.shields.io/badge/UI-Avalonia%2012.2%20LiquidGlass-4F46E5?style=flat-square)](https://avaloniaui.net/)
[![Version](https://img.shields.io/badge/Release-v3.0.2-10B981?style=flat-square)](https://github.com/AngiTQ/AngiTQToolbox-Windows/releases/tag/v3.0.2)

**AngiTQ工具箱 Windows 原生版** 采用 **C# (.NET 11 NativeAOT) + Avalonia 12.2 LiquidGlass UI + 原生 C++ 核心 (`angitq-core.dll`)** 构建，彻底告别 JVM 依赖与解释器开销，全量编译为原生机器码，原生适配 **Windows x64** 与 **Windows ARM64（骁龙 Snapdragon X 等设备）**，实现约 **0.2s–0.4s** 毫秒级冷启动，并在桌面端完整对齐 Android 端核心功能与交互体验。

---

## 核心特性

### 1. 液态玻璃原生体验与文件管理
- **Avalonia 12.2 LiquidGlass 界面**：提供浅色液态玻璃与深邃暗夜玻璃双主题，浮层与弹窗启用 Avalonia 12.2 原生 GPU 加速 `BackdropEffect` 实时毛玻璃效果；所有外观与偏好设置自动持久化。
- **桌面与触屏双优化**：文件列表与文件选择器同步采用 3/4 留白宽度方便鼠标框选多选；触屏设备支持勾选列上下滑动连续多选（与列表滚动零冲突）；退出目录或关闭文件查看后自动高亮并滚动定位「刚查看 / 刚退出」项。
- **100% 同步 Android 端冲突处理**：
  - **剪切 / 复制 / 拖放冲突弹窗**：并排对比源文件与目标文件（名称、缩略图预览、大小、修改时间与差异提示），支持自定义副本名（`文件名 - 副本.ext`）、一键重置副本名、跳过、直接替换（含文件/文件夹类型冲突防护）以及「对后续全部冲突应用此处理方式」。
  - **解压目标冲突弹窗**：支持单包解压、批量解压及定向提取前的同名冲突检测，提供「自动重命名冲突文件（创建副本）」「智能跳过」「覆盖已有」三种策略。
- **实用内置查看与交互**：内置 256KB 分页流式大文本 / Hex 查看编辑器（支持 UTF-8 / GBK / GB18030 / UTF-16 LE / Shift-JIS / Big5 切换、全文跨页搜索、2MB 内直接编辑保存）、内置图片查看器、目录选择器就地「+ 新建文件夹」以及移动存储设备热插拔实时刷新。

### 2. 极速压缩解压与分卷流式引擎
- **底层原生加速 (`angitq-core.dll`)**：深度集成 **7-Zip 26.06**（x64 MASM 汇编 / ARM64 NEON+Crypto 硬件加速）、**bit7z 4.1.0** 与 **UnRAR 7.30 Final**，搭配 .NET 11 NativeAOT（x86-64-v2 / ARM64 LSE）与多线程调度。
- **全格式支持**：
  - **解压**：`7Z`、`ZIP`、`RAR / RAR5`、`TAR`、`TAR.GZ / TGZ`、`TAR.BZ2 / TBZ2`、`TAR.XZ / TXZ`、`GZ`、`BZ2`、`XZ`、`ZST`、`WIM`、`ISO`、`CAB`、`ARJ`、`LZH`、`CPIO`、`APK / XAPK` 等。
  - **压缩**：`7Z`、`ZIP`（支持 AES-256 加密与 `.zip.001` 编号分卷）、`TAR`、`TAR.GZ`、`TAR.BZ2`、`TAR.XZ`、`GZ`、`BZ2`、`XZ`、`WIM`。
- **真伪分卷识别与流式多卷处理**：支持 ZIP / 7Z / RAR 多卷零临时拼合流式解压与目录预览、PKWARE `.z01/.zip` 规范暂存与解压前分卷完整性预检；内置文件头魔数深度检测，识别伪装分卷与后缀不符文件并支持一键重命名修正。
- **智能解压与定向提取**：默认自动创建同名子目录（`TAR.GZ/BZ2/XZ` 自动去除 `.tar` 后缀）、自动递归嵌套解压（最多 3 层，跳过 APK / Office 文档）与单文件夹自动防套娃；批量解压支持「解压到各自独立文件夹」与「解压到同一个当日文件夹 (`yyyy-MM-dd`)」双模式；支持压缩包内目录搜索与定向勾选提取；支持加密常用密码本（按需在解压弹窗中勾选启用）。

### 3. 12 大原生高级工具（离线运行 · 完成后一键跳转）
| 分类 | 工具列表 |
| :--- | :--- |
| **压缩与分卷 (3)** | 批量压缩引擎、图种 / 视频种伪装与还原、二进制文件头魔数检测与分卷纠错 |
| **音视频与图片 (5)** | 音视频格式转换（内置精简 FFmpeg）、视频转动图（高清 GIF / 动态 AVIF）、B 站 `.m4s` 缓存无损合并、图片批量处理（SkiaSharp 转码/缩放/序列命名）、4 种像素级无损图片混淆（与 Android 端互通） |
| **整理与安全 (4)** | 智能文件归类整理（按格式 / EXIF 年月 / 相机机型 + 一键撤销）、两阶段防冲突批量重命名（支持 `{seq3}` / `{time}` / `{exif_date}` / `{camera}` + 一键撤销）、JPEG EXIF / GPS 隐私无损清理与撤销、物理安全粉碎（1 遍随机 / DoD 3 遍覆写） |

### 4. 应用管理中心与诊断日志
- **单行一体化工具栏**：将范围筛选、排序、搜索、刷新与数量统计集成于单行布局；通过 Win32 注册表极速扫描 Windows 已装软件并支持一键定位安装目录、复制卸载命令与启动卸载。
- **APK / XAPK 解析**：离线解析 Android 安装包二进制清单（AXML）、包名、版本、权限与高清图标。
- **实时排查日志**：设置页内置排查日志窗口，支持实时查看、清空与导出 `.txt` 排障报告。

---

## 下载与系统要求

前往 [GitHub Releases (v3.0.2)](https://github.com/AngiTQ/AngiTQToolbox-Windows/releases/tag/v3.0.2) 获取对应架构安装包：

| 文件名 | 架构 | 类型 |
| :--- | :---: | :--- |
| `AngiTQToolbox-3.0.2.exe` | Windows x64 | 液态玻璃单文件安装版 |
| `AngiTQToolbox-v3.0.2-Windows-x64-Portable.zip` | Windows x64 | 免安装绿色便携版 |
| `AngiTQToolbox-3.0.2-arm64.exe` | Windows ARM64 | 液态玻璃单文件安装版 |
| `AngiTQToolbox-v3.0.2-Windows-arm64-Portable.zip` | Windows ARM64 | 免安装绿色便携版 |

**系统与硬件要求**：
- 操作系统：**Windows 10 (1809 及以上)** 或 **Windows 11**（无需额外安装 .NET 运行时或 Java）
- **x64 CPU**：需支持 `x86-64-v2` 指令集（2009 年后的主流 Intel / AMD 64 位处理器均支持）
- **ARM64 CPU**：需支持 `armv8.0-a + LSE`（骁龙 Snapdragon X / 8cx 等官方 Win11 ARM64 设备）

---

## 仓库结构

```text
AngiTQToolbox-Windows/
├── native/                                  # C++ 原生核心 (angitq-core.dll: 7-Zip/bit7z/UnRAR) 与液态玻璃安装器
├── windows-native/
│   ├── src/AngiTQToolbox.Core/              # .NET 11 零反射 P/Invoke 桥接、压缩/冲突/魔数/12 大工具引擎
│   ├── src/AngiTQToolbox.Desktop/           # Avalonia 12.2 LiquidGlass 桌面端 UI 与 ViewModel
│   └── tests/AngiTQToolbox.Core.Tests/      # xUnit 核心单元测试套件
├── .github/workflows/
│   └── build-windows-v3-avalonia.yml        # Windows x64 & ARM64 全自动 NativeAOT 构建与发布工作流
└── build-windows.bat                        # Windows 本地一键构建脚本
```

---

## 本地构建

环境依赖：**Visual Studio 2022+（C++ 桌面开发工具）**、**CMake 3.22+**、**.NET 11 SDK**。

```powershell
# Windows x64 一键构建（编译 C++ 内核 + 跑单测 + NativeAOT 发布 + 打包安装器）
.uild-windows.bat

# Windows ARM64 原生一键构建
.uild-windows.bat arm64
```
