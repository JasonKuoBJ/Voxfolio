# 声册 / Voxfolio

Android 录音与音频整理应用，支持蓝牙麦克风录音、按天归档、波形剪裁、顺序合并与 M4A 章节写入。

[中文](#中文) · [English](#english)

---

## 中文

<p align="center">
  <img src="docs/screenshots/home_zh.jpg" alt="首页" width="240" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/trim_zh.jpg" alt="波形剪裁" width="240" />
</p>

### 主要功能

- **录音**：支持任意蓝牙麦克风与手机自带/USB 麦克风切换；单声道/双声道可选；M4A 实时流式编码（长录音秒存），也支持无损 WAV；前台服务锁屏不断录。
- **按天归档**：授权「所有文件访问」后保存至 `/Recordings/每日录音/yyyy-MM-dd/`，系统文件管理器直接可见，卸载不丢失。
- **批量管理**：首页按天批量分享/删除，单日内支持按文件批量合并、转 M4A、分享、删除，文件详情可一键复制路径。
- **波形剪裁**：支持 WAV 和 M4A，双指或按钮缩放波形（最高 20×）、拖动定位、±0.3s / ±1s 微调（支持长按连续调节）、试听选区。
- **合并与章节**：支持跨天混拼、可选固定片头/片尾、章节命名模板；输出 M4A 时自动把每段原文件名写入章节信息，最新合并文件高亮展示。
- **语言与更新**：支持中文 / English 切换（默认跟随系统），可在设置中直接检查并下载 GitHub 新版本。

### 安装

到 [Releases](../../releases) 下载最新的 `Voxfolio-v*.apk` 安装即可（Android 8.0+）。

### 构建

需要 JDK 17 与 Android SDK 35：

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

Release 签名读取根目录 `keystore.properties`（未配置时自动使用 debug 签名）。

---

## English

Android voice recorder and clip organizer with Bluetooth mic support, daily folders, waveform trimming, ordered merging, and M4A chapter markers.

<p align="center">
  <img src="docs/screenshots/home_en.jpg" alt="Home" width="240" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/trim_en.jpg" alt="Trim" width="240" />
</p>

### Features

- **Recording**: Switch between any Bluetooth mic and phone/USB mic; Mono or Stereo; real-time streaming M4A (AAC-LC) encoding or lossless WAV; foreground service for lock-screen recording.
- **Daily Folders**: Saves to `/Recordings/每日录音/yyyy-MM-dd/` with All Files Access so files stay visible in File Manager and survive uninstall.
- **Batch Management**: Multi-select days or files to merge, convert to M4A, share, or delete; copy full path from File Details.
- **Waveform Trimming**: Supports WAV and M4A with up to 20× pinch/button zoom, panning, ±0.3s / ±1s nudging (with hold-to-repeat), and selection preview.
- **Merging & Chapters**: Merge mixed WAV/M4A clips across days with optional fixed intro/outro and filename templates; embeds each clip's filename as M4A chapter markers (QuickTime + Nero).
- **Language & Updates**: In-app Chinese / English switcher (follows system by default) and built-in GitHub Releases updater.

### Install

Download the latest `Voxfolio-v*.apk` from [Releases](../../releases) (Android 8.0+).

### Build

Requires JDK 17 and Android SDK 35:

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

### License

MIT
