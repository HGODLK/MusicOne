# Subsonic 主音源

兼容 Subsonic／OpenSubsonic 协议的自建服务器（Navidrome、Gonic、Airsonic、Ampache 等）。提供多服务器切换、首页、搜索、歌手、专辑、我喜欢、歌单编辑、播放与音质、歌词、随机电台和设置页。

已加入根工程并随宿主预装，随 `:app:assembleRelease` 一起打包。也可独立构建（`sourceSdk` 指向配套的 SDK AAR）：

```powershell
.\gradlew.bat -p source-packs/subsonic -PsourceSdk=<source-sdk-debug.aar> packageDebugSource
```

产物为 `build/outputs/source-packs/debug/subsonic-0.3.mscm`。0.3 起入口实现 `SourceRequestHeaderProvider`，最低宿主为 0.4.1（code 7）。正式包须使用固定签名，见[接入规范](../../接入文档/Agent音源接入完整规范.md#build)。

## 协议对应

| 功能 | 接口 | 说明 |
| --- | --- | --- |
| 登录 | `ping`、`getOpenSubsonicExtensions` | token＋salt；服务器返回 41 时改用编码密码 |
| 首页 | `getRandomSongs`、`getAlbumList2` | 随机推荐货架＋专辑推荐流（最新／常听／最近播放／收藏／随机），不提供相似推荐和收藏歌曲卡片 |
| 每日推荐 | `getRandomSongs` | 每台服务器每天抽一次并保存，当天不变 |
| 搜索 | `search3` | 歌曲、专辑、歌手 |
| 歌手、专辑 | `getArtist`、`getArtistInfo2`、`getAlbum` | 歌手歌曲按专辑逐页展开 |
| 我的 | `getStarred2`、`getPlaylists`、`getPlaylist` | 我喜欢＝星标歌曲，收藏＝星标专辑 |
| 收藏 | `star`、`unstar` | 歌曲和专辑 |
| 歌单编辑 | `createPlaylist`、`updatePlaylist`、`deletePlaylist` | 改序用 `createPlaylist` 带 `playlistId` 整体替换 |
| 播放 | `stream` | 原始（`format=raw`）、MP3 320k／128k（服务器转码） |
| 播放记录 | `scrobble` | 开始时报正在播放；听满一半（最多 4 分钟）或播完才计入次数；设置里可关闭 |
| 歌词 | `getLyricsBySongId`、`getLyrics` | 结构化歌词优先；服务器声明 songLyrics v2 时带 `enhanced=true` 取逐字 `cueLine` 和 translation／pronunciation 分轨；正文里残留的 `[mm:ss.xx]` 方括号逐字（Lyrico 默认写法，Navidrome 不认）由包内补解析；旧接口只接受 LRC 文本 |
| 电台 | `getRandomSongs` | 全曲库随机，排除本轮已播 |
| 音乐库范围 | `getMusicFolders` | 设置里勾选后，`search3`、`getRandomSongs`、`getAlbumList2`、`getStarred2` 附加 `musicFolderId`（多个时重复传参） |

## 设置页

- **服务器**：类型、版本、OpenSubsonic 与逐字歌词支持情况、当前使用的地址；“重新检测”重新读取扩展，服务器升级后不用重新登录。扩展版本以“名称@版本”记录（如 `songLyrics@2`）。
- **歌词与播放记录**：请求逐字歌词、上报播放记录两个全局开关，默认都开。
- **音乐库范围**：按服务器保存，都不选表示全部。
- **网络**（按服务器保存，登录页“高级选项”也能先填）：
  - 备用地址：接口请求连不上主地址时换备用地址并记住；在用备用地址时每 5 分钟后台用 2 秒超时试一次主地址，能通就切回。播放取址前先 ping 一次，让流地址跟上当前网络。
  - 封面地址会被宿主保存，固定用主地址，可改为固定用备用地址，不随网络切换。
  - 自定义请求头：接口、播放（`PlaybackAddress.headers`）和封面（`SourceRequestHeaderProvider`）都会带上，不能覆盖 Host 等连接层请求头。
  - 自签名 HTTPS：宿主信任用户安装的 CA 证书，包内不放宽校验。
