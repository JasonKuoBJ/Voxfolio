# 声册 / Voxfolio

一款简洁的 Android 录音与整理工具：支持蓝牙/手机麦克风录音、按天归档、全部录音平铺浏览、长音频高速剪裁、带章节合并以及应用内更新。

[中文](#中文) · [English](#english)

---

## 中文

<p align="center">
  <img src="docs/screenshots/home_zh.jpg" alt="首页" width="240" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/trim_zh.jpg" alt="波形剪裁" width="240" />
</p>

### 功能

- **录音**：支持任意蓝牙麦克风与手机/USB 麦克风切换；单声道 / 双声道可选；抗崩溃 M4A 实时流式编码（进程异常中断自动恢复，长录音秒存），也支持无损 WAV；后台前台服务 + WakeLock 不断录，通知栏大字实时计时，来电或蓝牙断开时自动暂停。
- **浏览、播放与存储**：授权「所有文件访问」后保存至 `/Recordings/每日录音/yyyy-MM-dd/`（卸载不丢失）；支持**按天分组**与**全部录音**平铺浏览（支持文件名搜索与 M4A / WAV 筛选）、按天与按文件批量管理；内置播放器支持 `1.0× / 1.5× / 2.0×` 倍速、`±15s` 快进/快退以及 M4A 章节一键跳转。
- **高速剪裁**：支持 WAV / M4A 秒开加载与最高 20× 波形缩放平移；起点/终点选中高亮，支持 `±0.3s` / `±1s` 微调及长按连续调节；M4A 剪裁无损直拷、瞬间保存。
- **合并与章节**：支持跨天混拼、可选固定片头/片尾、章节命名模板；同参数 M4A 支持无损高速直拼，合并时自动把每段原文件名写入章节信息，最新合并文件高亮标记。
- **外观、横屏、语言与更新**：支持明暗两种配色（跟随系统或手动切换浅色 / 深色，兼容 Material You 动态取色）；支持手机横屏与平板双栏自适应布局，可在设置中自由选择自动旋转 / 锁定竖屏 / 锁定横屏；支持中英文自动跟随系统或手动切换；设置内支持手动检查更新（检查与下载均支持多线路镜像回退）。

### 安装

前往 [Releases](../../releases) 下载最新的 `Voxfolio-v*.apk`（Android 8.0+）。

### 构建

需要 JDK 17 与 Android SDK 35：

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

Release 签名读取根目录 `keystore.properties`，未配置时回退为 debug 签名。

---

## English

A clean Android voice recorder and clip organizer with Bluetooth/built-in mic support, daily folders, flat all-recordings view, fast long-audio trimming, chaptered M4A merging, and built-in GitHub updates.

<p align="center">
  <img src="docs/screenshots/home_en.jpg" alt="Home" width="240" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/trim_en.jpg" alt="Trim" width="240" />
</p>

### Features

- **Recording**: Switch between any Bluetooth mic and phone/USB mic; Mono or Stereo; crash-resilient streaming M4A (recovers interrupted recordings automatically, instant save) or lossless WAV; foreground service with WakeLock, large live timer in the notification shade, and auto-pause on incoming calls or Bluetooth disconnect.
- **Organization & Playback**: Saves to `/Recordings/每日录音/yyyy-MM-dd/` (persists across uninstalls); browse **By Day** or in a flat **All Recordings** view with filename search and M4A/WAV filtering; built-in player supports `1.0× / 1.5× / 2.0×` speed, `±15s` skip, and M4A chapter jumping.
- **Fast Trimming**: Instant opening for long WAV/M4A files, up to 20× pinch/button waveform zoom & pan, active handle highlights, `±0.3s` / `±1s` nudging with hold-to-repeat, and lossless instant M4A trimming.
- **Merging & Chapters**: Merge mixed WAV/M4A clips across days with optional fixed intro/outro and filename templates; lossless fast packet-concat for matching M4A clips; embeds each clip's filename as M4A chapters (QuickTime + Nero) and highlights the latest merged file.
- **Theme, Layout, Language & Updates**: Light and Dark themes (follow system or manually switch in Settings, with Material You dynamic colors); responsive two-pane landscape & tablet layouts with customizable Auto / Portrait / Landscape rotation in Settings; Chinese / English language switching; manual update check in Settings with mirror fallback for both checking and downloading.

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
