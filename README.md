<div align="center">

<img src="screenshots/icon.png" width="96" alt="MusicOne">

# MusicOne

*专注统一视觉、流畅体验与直觉动效的 Android 音乐播放器*

[![License: GPL v3 or later](https://img.shields.io/badge/License-GPLv3%2B-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-green.svg)](https://developer.android.com)
[![Release](https://img.shields.io/github/v/release/HGODLK/MusicOne?color=orange)](https://github.com/HGODLK/MusicOne/releases)

[📥 下载安装包](https://github.com/HGODLK/MusicOne/releases) • [✨ 核心特性](#-核心特性) • [🎨 自定义播放器](#-自定义播放器) • [📡 多音源整合](#-多音源整合) • [📑 歌单体系](#-歌单体系) • [🎼 音频格式](#-本地音频格式支持) • [📖 接入文档](接入文档/README.md)

</div>

---

MusicOne 是一款基于 Jetpack Compose 构建的 Android 音乐播放器，支持 Android 6.0 及以上系统。

摒弃繁杂的社交模块与广告推广，采用音源解耦架构，专注于顺滑的手势交互、全方向横竖屏连续转屏动效、本地无损解码与纯净音频输出。

> **提示**：应用内置 Profile 性能配置。首次启动或更新后，系统后台执行优化时可能短暂发热或掉帧，稍等片刻即可恢复。

<details open>
  <summary>手机</summary>
  <br>
  <table width="100%">
    <tr>
      <td width="50%"><img src="screenshots/phone-landscape-lyrics.webp" alt="横屏双栏歌词"></td>
      <td width="50%"><img src="screenshots/phone-landscape-clock.webp" alt="横屏动态时钟"></td>
    </tr>
    <tr>
      <td width="50%"><img src="screenshots/phone-lyrics.webp" alt="逐行歌词"></td>
      <td width="50%"><img src="screenshots/phone-home.webp" alt="首页推荐"></td>
    </tr>
    <tr>
      <td width="50%"><img src="screenshots/phone-playlist.webp" alt="歌单详情"></td>
      <td width="50%"><img src="screenshots/phone-my.webp" alt="我的音乐"></td>
    </tr>
  </table>
</details>

<details>
  <summary>平板（点击展开）</summary>
  <br>
  <table width="100%">
    <tr>
      <td width="50%"><img src="screenshots/tablet-player.webp" alt="横屏双栏播放器"></td>
      <td width="50%"><img src="screenshots/tablet-playlist.webp" alt="大屏歌单详情"></td>
    </tr>
    <tr>
      <td width="50%"><img src="screenshots/tablet-home.webp" alt="大屏首页推荐"></td>
      <td width="50%"><img src="screenshots/tablet-my.webp" alt="大屏个人中心"></td>
    </tr>
  </table>
</details>

## ✨ 核心特性

- **直觉交互与连续动效**：顺滑的手势操作与全方向横竖屏连续转屏过渡，提供横屏双栏歌词、动态时钟与随曲目自适应的主题色体验。
- **自定义播放器**：支持导入 `.mscs` 格式自定义播放页，自由定制界面布局、字体图片、律动反馈与转屏动画，也可随音源一并分发。
- **自然过渡**：切歌时自动分析节奏与人声并平滑混音衔接，背景与封面随过渡过程自然渐变。
- **桌面歌词与歌词体验**：支持自由拖动悬浮窗与移入状态栏，可调节宽度与双击暂停/播放，配色跟随主音源并支持长句滚动；播放页支持逐字/逐行歌词、日韩语注音、自定义字体与多语言歌词显示，以及多格式本地歌词导入。
- **音乐助手 Mio**：可接入 DeepSeek 等大模型服务，使用个人 API Key 辅助找歌、推荐与整理歌单。*注：API 调用费用由用户自行承担，费用高低随歌单规模变化，歌单越大、需读取的歌曲越多，费用通常越高。*
- **音频调节与纯净输出**：内置完整本地音乐库与多格式无损解码，提供图形/参数均衡器、左右声道平衡与合并单声道（按输出设备分别记忆，支持参数导入导出），并支持外接 USB DAC 独占输出（Bit-Perfect）及设备硬件音量调节。

## 🎨 自定义播放器

MusicOne 支持导入纯数据格式（`.mscs`）的自定义播放器，支持自由定制页面布局、自带字体与图片资源、音频律动、逐字歌词动效以及横竖屏连续转屏过渡，可在「设置 → 播放器管理」随时切换、导出或还原内置经典播放页。具体制作与字段说明见[播放器接入规范](接入文档/播放器接入规范.md)。

你也可以直接在应用内通过音乐助手 **Mio** 定制播放页：描述想法或发送参考图，Mio 会按内置规范编写草稿、在后台离屏渲染截图自检并把效果发回聊天，支持全屏交互试玩、导出 `.mscs` 文件，以及经原生确认一键导入或切换（支持撤销）。

应用导入弹窗内已集成「测试」入口，可直接下载体验 [测试播放器](测试播放器) 目录中收录的 16 款作品。这 16 款播放器全部由 AI 自主生成，我个人最喜欢 **DeepSeek** 和 **Opus 5.5**；欢迎大家和你们的牢克、肥鱼、氖龙、防御龙等等一起定制自己喜欢的播放器！

## 📡 多音源整合

MusicOne 采用音源解耦设计，各音源作为独立模块与播放核心分离，支持多主音源自由切换。音源开发与扩展规范见[接入文档](接入文档/README.md)。

- **核心分离**：播放核心负责音频解码与队列调度；各音源独立处理界面展示与网络请求，互不影响。
- **主音源与补充音源**：主音源在未被选为主音源时作为补充音源使用，仍可播放各自曲目并参与跨源混播；仅被选为主音源时承载首页推荐、搜索与个人收藏体系。
- **跨源混播与统一调度**：抹平不同平台的格式与接口差异，支持将不同音源曲目加入同一播放队列混合播放，界面自适应匹配曲目所属音源的主题色。
- **直连与数据保留**：在线播放与音质档位遵循对应平台账号权限，登录凭据保存在本地私有存储，请求直连对应平台不设中转服务器；更新音源不影响登录，删除音源时仅清理该音源自身凭据与私有数据，本地歌单、播放历史与缓存均会保留。

### 内置音源一览

| 音源 | 定位 | 说明 |
| :--- | :--- | :--- |
| **qq / kg** | 主音源 | 支持首页推荐、搜索、歌单同步与跨源混播 |
| **wyy** | 主音源 | 原开发者 Killy 已停止维护，当前暂不内置，后续版本将重新支持 |
| **Subsonic** | 主音源（预览版） | 可连接 Navidrome 等自建音乐服务器，支持歌单、歌词与服务器选项配置 |
| **bili** | 补充音源 | 支持输入 BV 号或链接解析播放，亦可订阅同步账号收藏夹 |
| **WebDAV** | 补充音源（预览版） | 支持连接网盘或自建目录浏览、读取内嵌封面歌词、播放与书签订阅，尚未经过大规模验证 |


- **LX 主音源（社区独立维护）**：详见[独立项目仓库](https://github.com/Cocoeew/lx-source-musicone)与[最新 Release](https://github.com/Cocoeew/lx-source-musicone/releases)。
## 📑 歌单体系

在“我的”页面中，歌单按入口与管理维度分为两级结构，支持分区左右滑动切换：

- **一级歌单**（常驻核心入口）：
  - **我喜欢**：个人红心收藏主入口，登录后与主音源云端双向同步，支持自定义按钮行为。
  - **综合歌单**：跨音源常驻歌单，支持将不同音源曲目统一加入其中进行混合管理与播放。
- **二级歌单**（分类歌单列表）：
  - **自建与平台收藏**：承载日常自建歌单与平台收藏歌单，支持多选、排序、编辑及跨源曲目自由组合。
  - **订阅歌单**：面向外部音频收藏夹与目录书签，保持与远端更新同步，可直接播放或一键转存至自建歌单。

所有歌单与专辑均支持排序，点击播放时按当前排序顺序播放。

## 🎼 本地音频格式支持

支持 `MP3`、`FLAC`、`WAV`、`AAC`、`M4A`、`OGG`、`OGA`、`OPUS`、`APE`、`WV`、`DSF`、`DFF`、`ALAC`、`AIFF`、`AIF`、`MP4` 等音频格式，支持外接 USB DAC 独占输出（Bit-Perfect）。

*注：WV 暂不支持 Hybrid 双文件（`.wv` + `.wvc`）；DFF 暂不支持 DST 压缩；DSD 暂不支持 ISO 镜像及 DoP 直出。*

## 👥 开发者与鸣谢

### 开发者

- **ShuyunR** ([@HGODLK](https://github.com/HGODLK)) - 架构设计、交互体系与音频工程

### 音源开发

- **Killy** ([@Killy806](https://github.com/Killy806)) - wyy 音源包开发

### 测试鸣谢

- **Loka**
- **AcFeng-J** ([@AcFeng-J](https://github.com/AcFeng-J))
- **ZJiaYi106** ([@ZJiaYi106](https://github.com/ZJiaYi106))
- **Flam1ng** ([@Flam1ngQAQ](https://github.com/Flam1ngQAQ))
- **几番**
- **Megumi** ([@MegumiTvT](https://github.com/MegumiTvT))

---

感谢开源社区中 FFmpeg、ExoPlayer / Media3 及相关音频开源项目的杰出贡献。

## 📄 开源协议

本项目采用 [GNU General Public License 第 3 版或后续版本](LICENSE)（`GPL-3.0-or-later`）开源，适用于主程序、音源 SDK、项目自有音源包、示例、工具、文档及自有资源。

第三方代码、依赖与资源保留各自的版权和许可证声明，包括原有 MIT、Apache-2.0、LGPL 及字体许可证；项目整体采用 GPLv3 不会替换这些声明。分发本项目或其修改版的二进制时，应遵循 GPLv3 提供对应源码及构建所需的相关脚本。

## ⚠️ 免责声明

请遵守各平台服务条款，使用风险自负。所有在线音源、媒体数据及相关知识产权均归属原始平台与版权方所有，本项目不提供任何音频抓取、越权破解或商业化营利服务。
