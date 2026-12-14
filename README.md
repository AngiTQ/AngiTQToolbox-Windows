# AngiTQ工具箱 Windows 桌面版 (v2.0.0)

基于 Kotlin + Compose Multiplatform Desktop + 原生 C++ JNI 引擎打造的 **AngiTQ工具箱** Windows 桌面端（`.exe` 安装版 + 绿色免安装版），100% 同步 Android 端 `v1.12.4` 视觉图标、LiquidGlass 液态玻璃质感与全部核心能力，并针对 Windows 桌面端键鼠操作习惯深度优化。

## 核心特性

- **视觉与图标同步**：同步 Android 端 `#CBE9FD` 浅蓝背景头像图标（`.ico` / 窗口任务栏 / 关于页），采用 LiquidGlass 液态玻璃卡片与自适应悬浮导航栏（宽屏侧边悬浮 Rail / 窄屏底部悬浮胶囊），支持浅色 Indigo 与暗黑 OLED 主题。
- **全能压缩与双模式分卷**：
  - 原生 C++ `unrar-jni.dll` 集成 **UnRAR 7.30 正式版** + **7-Zip 26.06** + **bit7z 4.1.0** + **Zip4j 2.12.0**。
  - 支持 `zip / 7z / tar / wim / gz / bz2 / xz` 压缩与全格式解压、编码页切换、网盘乱码分卷二进制零重命名解压。
  - **ZIP 支持双分卷模式**：数字分卷（`.zip.001/.zip.002`）与传统 PKWare 分卷（`.z01/.z02/.zip`），支持自定义小数分卷大小（`KB / MB / GB`）、0~9 压缩等级、固实压缩、AES-256 / ZipCrypto 与密码记忆。
- **内置 FFmpeg（开箱即用）**：打包阶段自动内置静态 `ffmpeg.exe` 与 `ffprobe.exe`，免配置直接运行 **音视频格式转换 (EzConvert)** 与 **B 站缓存 m4s 无损合并**。
- **7 大高级工具**：音视频转换压缩/裁剪/转 GIF、B 站手机/PC 缓存无损合并、文件伪装（图种/视频种/AES-256 加密 PNG）、图片像素混淆（4 种算法无损互通）、EXIF 无损编辑与一键去 GPS、批量重命名（两阶段防冲突+撤销）、魔数检测与后缀修复。
- **应用管理中心**：Windows 已安装软件管理（64/32 位 & 当前用户注册表扫描、定位目录、卸载）+ Android `APK / APKS / XAPK / APKM` 静态解析器。
- **Windows 桌面交互**：快速访问侧边栏与磁盘列表、右键完整上下文菜单、双击内置高速图片查看器、视频/音频直接调用系统默认播放器、大文件 64KB 分页文本/Hex 查看器、全局拖放及全套快捷键（`Ctrl+C/X/V/Z`、`Ctrl+A`、`F2`、`F5`、`Delete`/`Shift+Delete`、`Backspace`、`Esc`）。
