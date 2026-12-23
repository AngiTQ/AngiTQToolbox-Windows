# AngiTQ工具箱 Windows 桌面版 (v2.0.11)

基于 Kotlin + Compose Multiplatform Desktop + 原生 C++ JNI 引擎打造的 **AngiTQ工具箱** Windows 桌面端（`.exe` 安装版 + 绿色免安装版，原生支持 x64 & ARM64），100% 同步 Android 端 `v1.12.7` 视觉图标、LiquidGlass 液态玻璃质感与全部核心能力，并针对 Windows x64 与 ARM64 桌面端深度优化。

## 核心特性

- **视觉与图标同步**：同步 Android 端 `#CBE9FD` 浅蓝背景头像图标（`.ico` / 窗口任务栏 / 关于页），采用 LiquidGlass 液态玻璃卡片与自适应悬浮导航栏（宽屏侧边悬浮 Rail / 窄屏底部悬浮胶囊），支持浅色 Indigo 与暗黑 OLED 主题。
- **极速冷启动优化（v2.0.11 新增，x64 & ARM64 专项提速）**：
  - 构建期原生生成 **JVM AppCDS 共享类归档（`app-cds.jsa`）**，冷启动直接内存映射数千个 Compose / Skiko / Kotlin / JDK 类；禁用冗余的传统 Java2D D3D9 管线（避免 Windows ARM64 Adreno 触发 D3D9On12 探测），保留 Skiko 硬件加速。
  - 彻底消除首帧主线程 5 处同步阻塞：移除无用的 Swing 系统外观初始化、深色模式改走原生 Win32 `RegGetValueW`（`<0.05ms` 零 `reg.exe` 子进程）、`AppSettingsStore` 增加内存缓存、图标改用原生 Skia 解码 + 后台链式降采样、盘符与快捷目录移至异步 IO 线程探测。
- **全能高速压缩与 64 位零拷贝多分卷解压引擎**：
  - 原生 C++ `unrar-jni.dll` 集成 **UnRAR 7.30 正式版** + **7-Zip 26.06** + **bit7z 4.1.0** + **Zip4j 2.12.0**。
  - **x64 & ARM64 全链路编译与 I/O 加速（v2.0.10 新增）**：
    - 全平台启用 MSVC `/O2 /Oi /Ot /Gw /GL` + `/LTCG /OPT:REF /OPT:ICF` 链接时全局优化；Windows x64 额外启用 7-Zip 官方 MASM 汇编 LZMA/LZMA2 高速解码器（`LzmaDecOpt.asm` / `Z7_LZMA_DEC_OPT`），Windows ARM64 全量激活 NEON / ARMv8 Crypto AES / CRC32 硬件加速。
    - 底层 `CFileOutStream` 新增 256 KB 懒分配写入缓冲，`InputFile` 启用 Win32 `FILE_FLAG_SEQUENTIAL_SCAN` 顺序预读标志，多分卷流与分卷切片升级至 1 MB 大缓冲，大幅降低 NTFS 小文件密集写入开销。
    - 加密 ZIP 原生透传 `em=AES256` / `em=ZipCrypto`，默认走硬件 AES-NI / ARMv8 Crypto 加速；多线程上限针对桌面 x64 / 骁龙 ARM64 调优（7z/XZ 最高 12 线程，ZIP/BZ2/WIM 最高 16 线程）。
  - **超 15GB 加密多分卷零拷贝直读 & 0% 毫秒级密码预检**：解压 `.7z.001/.7z.002/...` 或数字切片 `.zip.001` 时直接跨分卷连续读取，免去临时物理合并与双倍磁盘占用；密码错误 1 秒内即时报错并支持底层即时中断。
  - 支持 `zip / 7z / tar / wim / gz / bz2 / xz` 压缩与全格式解压、编码页切换、网盘乱码分卷二进制零重命名解压，以及 **Office 与压缩包双向伪装智能识别**。
  - **ZIP 支持双分卷模式**：数字分卷（`.zip.001/.zip.002`）与传统 PKWare 分卷（`.z01/.z02/.zip`），支持自定义小数分卷大小（`KB / MB / GB`）、0~9 压缩等级、固实压缩、AES-256 / ZipCrypto 与密码记忆。
- **内置 FFmpeg（开箱即用）**：打包阶段自动内置静态 `ffmpeg.exe` 与 `ffprobe.exe`，免配置直接运行 **音视频格式转换** 与 **B 站缓存 m4s 无损合并**。
- **7 大高级工具**：
  - **文件伪装（图种 / 视频种）**：支持原生多线程 **7-Zip** 高速打包 **ZIP / 7Z**（支持加密），或直接零重压拼接官方 **RAR（RAR4/RAR5）** 及已有加密压缩包至图片/视频尾部，并自动识别与高速还原（与 Android 端完全互通）。
  - 音视频转换压缩/裁剪/转 GIF、B 站手机/PC 缓存无损合并、图片像素混淆（4 种算法无损互通）、EXIF 无损编辑与一键去 GPS、批量重命名（两阶段防冲突+撤销）、魔数检测与后缀修复。
- **应用管理中心**：Windows 已安装软件管理（64/32 位 & 当前用户注册表扫描、定位目录、卸载）+ Android `APK / APKS / XAPK / APKM` 静态解析器。
- **Windows 桌面交互**：快速访问侧边栏与磁盘列表、右键完整上下文菜单、双击内置高速图片查看器与 `.exe` 原生安装支持、视频/音频直接调用系统默认播放器、大文件 64KB 分页文本/Hex 查看器、全局拖放及全套快捷键（`Ctrl+C/X/V/Z`、`Ctrl+A`、`F2`、`F5`、`Delete`/`Shift+Delete`、`Backspace`、`Esc`）。
