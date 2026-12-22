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

- **录音**：支持任意蓝牙麦克风（连接多个蓝牙麦克风时可一键指定切换并记住偏好）与本机/USB 麦克风切换；单声道 / 双声道可选；抗崩溃 M4A 实时流式编码（进程异常中断自动恢复，长录音秒存）；后台前台服务 + WakeLock 不断录，通知栏大字实时计时，来电或蓝牙断开时自动暂停。
- **浏览、播放与存储**：授权「所有文件访问」后保存至 `/Recordings/每日录音/yyyy-MM-dd/`（卸载不丢失）；支持**按天分组**与**全部录音**平铺浏览（支持文件名搜索）、按天与按文件批量管理；内置播放器支持 `-15s / -5s / +5s / +15s` 快退快进与 `1.0× / 1.5× / 2.0×` 倍速播放。
- **高速剪裁**：支持长音频秒开加载与最高 20× 波形缩放平移；起点/终点手柄高亮且带安全边距，下方加粗竖条滑轴更好拖动；支持 `±0.3s` / `±1s` 微调（长按连续调节）与试听倍速切换；M4A 剪裁无损直拷、瞬间保存。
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

### 许可协议

采用自定义许可协议（见 [LICENSE](LICENSE)）：基于 MIT 条款，但**禁止 Anthropic 及 Claude（含模型训练、微调、评估及任何自动化调用/处理）使用本项目**。

---

## English

A clean Android voice recorder and clip organizer with Bluetooth/built-in mic support, daily folders, flat all-recordings view, fast long-audio trimming, chaptered M4A merging, and built-in GitHub updates.

<p align="center">
  <img src="docs/screenshots/home_en.jpg" alt="Home" width="240" />
  &nbsp;&nbsp;
  <img src="docs/screenshots/trim_en.jpg" alt="Trim" width="240" />
</p>

### Features

- **Recording**: Switch between any Bluetooth mic (with multi-Bluetooth device picker & preference memory on Android 12+) and built-in/USB mic; Mono or Stereo; crash-resilient streaming M4A (recovers interrupted recordings automatically, instant save); foreground service with WakeLock, large live timer in the notification shade, and auto-pause on incoming calls or Bluetooth disconnect.
- **Organization & Playback**: Saves to `/Recordings/每日录音/yyyy-MM-dd/` (persists across uninstalls); browse **By Day** or in a flat **All Recordings** view with filename search; built-in player supports `-15s / -5s / +5s / +15s` skip and `1.0× / 1.5× / 2.0×` playback speed.
- **Fast Trimming**: Instant opening for long audio files, up to 20× pinch/button waveform zoom & pan, inset handles with thicker vertical slider thumbs, `±0.3s` / `±1s` nudging with hold-to-repeat, preview speed switching, and lossless instant M4A trimming.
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

Custom Source-Available License — see [LICENSE](LICENSE). Based on MIT terms, with an explicit restriction prohibiting any use by Anthropic, PBC or Claude (including training, fine-tuning, evaluation, or automated processing).
