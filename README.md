# AngiTQ工具箱 · Windows 桌面版

基于 **Kotlin + Jetpack Compose Multiplatform Desktop + 原生 C++ JNI (`unrar-jni.dll`)** 构建的 Windows 轻量核心工具箱，与 Android 端 **AngiTQ工具箱** 100% 互通。

## 核心功能

1. **文件浏览与全能压缩/解压**
   - 集成 **7-Zip 26.06 + bit7z 4.1.0 + UnRAR 7.30 beta 2 + Zip4j 2.12.0** 与 `LegacyEncoding` (GBK / GB18030 / Big5)。
   - 支持直接从 Windows 资源管理器拖放文件/压缩包到窗口。
   - 内置与 Android 版同源的 **6 大二进制真伪分卷识别与拓扑重构引擎**，支持：
     - 伪分卷识别与一键纠错；
     - **PKWare ZIP 改后缀分卷免改名直接合并解压**（如 `123.z01zx` + `123.z02` + `123.zip`）；
     - RAR4/RAR5 跨前缀分卷链与字节切分分卷自动识别；
     - 压缩支持 `7z / zip / tar / gz / bz2 / xz / wim`、AES 加密及分卷压缩。
2. **文件伪装与加密还原**
   - 图种 / 视频种合成（封面图片/视频 + AES-256 ZIP 载荷）与自动偏移探测提取。
   - `_ANGITQ_MENC_` AES-256-CBC 加密伪装 PNG 制作与解密还原，与手机端完全互通。
3. **图片像素混淆与还原（6 种算法）**
   - 完整移植 Android 端全部 6 种算法（番茄混淆 Hilbert 曲线、32×32 方块混淆、行像素混淆、逐像素混淆、PicEncrypt 行打乱、PicEncrypt 行列打乱），支持实时双栏预览与多图无损 PNG 批处理。
4. **B 站缓存无损合并 (MP4)**
   - 同时支持 **Windows PC B 站客户端缓存**（`videoInfo.json` / `.videoInfo` + `*-1-*.m4s`，自动剥离头部 9 字节 `'000000000'` 混淆）与 **Android 手机端缓存**（`entry.json` + `video.m4s` / `audio.m4s`）。
   - 通过 FFmpeg (`-c copy -movflags +faststart`) 极速无损封装为标准 MP4。

## 如何构建 Windows `.exe`

### 方式一：GitHub Actions 云端自动编译（推荐）
将 `github-workflow-template/build-windows-release.yml` 复制或新建为 `.github/workflows/build-windows-release.yml`，推送后即可在 **Actions** 中自动完成 `unrar-jni.dll` + 便携版 `.zip` + `.exe` 安装包的云端编译（推送 `v1.0.0` 标签时还会自动发布 Release）。

### 方式二：在 Windows 本地一键编译
需安装 **Visual Studio 2022 (C++ 桌面开发)**、**CMake 3.22+**、**JDK 21+**（打包 `.exe` 安装包还需 WiX Toolset 3.x），在仓库根目录运行：

```bat
build-windows.bat
```

产物位于：
- 免安装便携版：`desktop\build\compose\binaries\main\app\AngiTQToolbox\AngiTQToolbox.exe`
- Windows 安装程序：`desktop\build\compose\binaries\main\exe\`
