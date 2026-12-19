# VoiceBind（声册）

<p align="center">
  <strong>一款轻量、零第三方音频库的 Android 录音与整理工具——录完即归档，剪裁拼接成章</strong><br/>
  <strong>A lightweight, zero-third-party-audio-library Android voice recorder built for organizing, trimming, and binding clips into chaptered audio</strong>
</p>

<p align="center">
  <a href="#中文说明">中文说明</a> ·
  <a href="#english">English</a>
</p>

---

<a id="中文说明"></a>

## 中文说明

**VoiceBind（声册）** 是一款专为日常语音记录、播客/有声内容录制打造的 Android 应用。支持连接任意蓝牙麦克风（如 DJI Mic 2、蓝牙耳机等）或手动切换手机自带 / USB 麦克风录音，按天自动归类到系统 `Recordings` 目录，并内置波形剪裁、固定片头片尾合并、M4A 章节自动写入与批量管理功能。

### 📸 界面预览

<p align="center">
  <img src="docs/screenshots/home_zh.jpg" alt="声册首页" width="260" />
  &nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/trim_zh.jpg" alt="波形剪裁" width="260" />
</p>

### ✨ 核心功能

- **多音源与声道切换**
  - 支持任意 HFP/SCO **蓝牙麦克风**与**手机自带 / USB 麦克风**一键切换；
  - 支持 **单声道**（默认）与 **双声道立体声**（手机/USB 支持 48 kHz 立体声，蓝牙通道受协议限制自动回落单声道）；
  - 支持 **M4A (AAC-LC)**（默认，体积约为 WAV 的 1/4～1/8）与 **WAV**（无损 PCM）切换，所有设置自动记忆。
- **后台稳录与音频焦点**
  - 基于前台服务 + 通知栏控制（暂停 / 继续 / 停止），锁屏或切后台录音不中断；
  - 录音或播放时自动请求系统音频焦点，暂停手机中其它正在播放的媒体；
  - 极短空录音自动清理不留残档；异常强杀时未写完的 WAV 头下次打开自动修复。
- **按天归类 & 公共目录存储**
  - 授权「所有文件访问」权限后，自动保存至 `/storage/emulated/0/Recordings/每日录音/yyyy-MM-dd/`，系统文件管理器直接可见，卸载 App 不丢失；
  - 首页日期列表按最新一天置顶，支持长按或点击「管理」按天批量分享、删除。
- **文件管理 & 详情**
  - 支持播放（可拖动进度条，返回页面自动停止）、重命名（弹窗自动避让输入法）、单条/批量转 M4A、单条/批量分享、单条/批量删除；
  - 「文件详情」弹窗展示完整保存路径（支持一键复制）、格式、时长、大小、采样率/声道与修改时间。
- **波形剪裁**
  - 同时支持 WAV 与 M4A 剪裁：波形预览、双滑块选区、`±0.1s` 微调、选区试听、另存为新文件或覆盖原文件。
- **顺序合并 & M4A 章节写入**
  - 支持 WAV/M4A 混拼、跨天多选、上下调整顺序（采样率/声道不同时自动流式重采样与声道转换）；
  - 支持设置并记忆可选的 **固定开头 / 固定结尾** 录音，一键开关；
  - 合并命名弹窗内置 `yyyyMMdd第X章名称（序号）` 快捷模板（同时可自由完整修改）；
  - 合并输出 M4A 时，自动以每段原文件名与实际时长写入 **QuickTime (`text` 轨 + `tref/chap`)** 与 **Nero (`udta/chpl`)** 双标准章节信息；
  - 最新合并文件会在首页日期卡片与单日列表中高亮展示。

### 📥 安装使用

1. 前往本仓库的 **[Releases](../../releases)** 页面下载最新的 `VoiceBind-v*.apk` 并安装到 Android 手机（需 Android 8.0 及以上）。
2. 首次打开授予麦克风、蓝牙连接与通知权限；建议点击首页提示开启「所有文件访问」权限，以便录音直接保存到系统 `Recordings/每日录音/` 目录。

### 🛠️ 本地构建

- **环境要求**：JDK 17、Android SDK 35、Gradle 8（或 Android Studio）
- **Debug 包**：
  ```bash
  ./gradlew assembleDebug
  ```
- **Release 包**（需先在项目根目录配置 `keystore.properties` 指向你的 `.jks` 证书，否则自动回退为 debug 签名）：
  ```bash
  ./gradlew assembleRelease
  ```

### 📁 项目结构

```text
app/src/main/java/com/jasonkuo/dailyrecorder/
├── MainActivity.kt              页面导航与全局进度弹窗
├── audio/
│   ├── BluetoothMicManager.kt   蓝牙麦克风检测与 SCO 路由（Android 12+ / 旧版兼容）
│   ├── AudioFocusHelper.kt      系统音频焦点管理
│   ├── WavRecorder.kt           AudioRecord → WAV 写入（支持单/双声道及自动回落）
│   ├── WavFile.kt               WAV 解析/修复、剪裁、拼接（含声道转换与线性重采样）、波形峰值
│   ├── AacCodec.kt              基于系统 MediaCodec/MediaMuxer 的 WAV ↔ M4A (AAC-LC) 编解码
│   ├── Mp4Chapters.kt           M4A 双标准章节盒写入（QuickTime text 轨 + Nero chpl）
│   └── AudioPlayer.kt           MediaPlayer 封装（支持区间试听与音频焦点）
├── data/
│   ├── AppSettings.kt           SharedPreferences 偏好设置
│   └── RecordingRepository.kt   按天目录结构、Recordings 公共目录迁移与媒体库刷新
├── service/RecordingService.kt  前台录音服务、空录音清理及停录自动转码 M4A
└── ui/                          Jetpack Compose (Material 3) 界面与 ViewModel
```

---

<a id="english"></a>

## English

**VoiceBind** is a lightweight Android recording and audio organization app built with **Kotlin + Jetpack Compose (Material 3)** and **zero third-party audio libraries**. It lets you record from any Bluetooth microphone (e.g., DJI Mic 2, Bluetooth headsets) or the phone's built-in / USB microphone, automatically organizes clips by date in the public `Recordings` folder, and binds them into clean, chaptered M4A files with waveform trimming, optional fixed intro/outro clips, and batch management.

### 📸 Screenshots

<p align="center">
  <img src="docs/screenshots/home_en.jpg" alt="VoiceBind Home" width="260" />
  &nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/trim_en.jpg" alt="Waveform Trim" width="260" />
</p>

### ✨ Features

- **Flexible Audio Input & Format**
  - Switch between any HFP/SCO **Bluetooth microphone** and the **phone / USB microphone**;
  - Choose **Mono** (default) or **Stereo** (48 kHz stereo on phone/USB mics; Bluetooth SCO automatically falls back to mono due to HFP protocol limits);
  - Save as **M4A (AAC-LC)** (default, ~4×–8× smaller than WAV) or lossless **WAV**; all preferences persist across restarts.
- **Reliable Background Recording & Audio Focus**
  - Foreground service with notification controls (Pause / Resume / Stop) keeps recording alive when the screen is locked;
  - Requests Android `AudioFocus` during recording and playback to automatically pause other media apps;
  - Automatically discards empty/ultra-short recordings and repairs truncated WAV headers after unexpected termination.
- **Daily Organization & Public Storage**
  - Saves to `/storage/emulated/0/Recordings/每日录音/yyyy-MM-dd/` once All Files Access is granted, keeping recordings visible in system file managers and safe across app uninstalls;
  - Newest day stays pinned at the top, with batch day management (multi-select share & delete).
- **File Management & Details**
  - Built-in playback with seek bar (auto-stops when navigating back), keyboard-aware rename dialog, single/batch WAV-to-M4A conversion, single/batch sharing, and batch delete;
  - File Details dialog showing full storage path (with one-tap copy), format, duration, size, sample rate/channels, and timestamp.
- **Waveform Trimming**
  - Supports both WAV and M4A: waveform preview, dual-thumb range slider, `±0.1s` nudge buttons, selection preview playback, save as new file or overwrite original.
- **Ordered Merging & M4A Chapters**
  - Merge any mix of WAV and M4A clips across days with custom ordering (automatic streaming channel conversion & linear resampling when formats differ);
  - Persistent optional **Fixed Intro / Fixed Outro** clips with one-tap toggles;
  - Structured filename template (`yyyyMMdd第X章Name（N）`) with full custom editing;
  - Automatically embeds each merged clip's filename and timestamps as **dual-standard M4A chapter markers** (QuickTime `text` track + `tref/chap` AND Nero `udta/chpl`);
  - Highlights the most recently merged file both on the home day card and inside the day's recording list.

### 📥 Installation

1. Download the latest `VoiceBind-v*.apk` from **[Releases](../../releases)** and install it on an Android device (Android 8.0 / API 26+).
2. Grant Microphone, Bluetooth, and Notification permissions on launch, and optionally grant **All Files Access** from the home banner to store recordings directly under `Recordings/每日录音/`.

### 🛠️ Build from Source

- **Requirements**: JDK 17, Android SDK 35, Gradle 8 (or Android Studio)
- **Debug APK**:
  ```bash
  ./gradlew assembleDebug
  ```
- **Release APK** (add `keystore.properties` at the repo root for custom release signing; otherwise falls back to debug signing):
  ```bash
  ./gradlew assembleRelease
  ```

### 📄 License

MIT License
