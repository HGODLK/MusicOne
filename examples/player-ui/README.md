# 音源自带播放页示例

音源不再实现任何播放页接口，只在音源清单 `musicone-source.json` 中增加 `players` 字段，把 `.mscs` 放进音源包的 `assets/players/`。宿主会复用播放器管理里已有的校验、选择、设置与开合流程；本目录不是独立 Gradle 工程。

## 最小接线

1. 把 [musicone-source.json](musicone-source.json) 里的 `players` 数组合并进已有主音源清单，按需修改 `id`、`name` 与 `asset`。
2. 把制作好的 `.mscs`（ZIP 格式，根目录含 `manifest.json`）放到 `src/main/assets/players/example.mscs`。
3. 按现有方式构建并导入音源包；重启后在“设置 → 播放器管理 → 音源提供”中可看到并选择该播放器。

```json
"players": [
  { "id": "example", "name": "示例播放器", "asset": "players/example.mscs", "default": true }
]
```

- `id` 在音源内唯一，发布后不要改；更改它会让用户设置和已保存选择失效。
- `asset` 必须是音源包 `assets` 下的相对路径且以 `.mscs` 结尾，不能越出包目录。
- `default` 可选且最多一个：用户选择“跟随主音源”时使用它；不写时跟随模式仍为宿主经典页，不会替用户切换其它播放器。
- 单个播放页缺失或内容不合规时只会跳过该条目并记录原因，音源本身和其它能力照常安装使用。
- 旧版 `SourcePlayerUiProvider` / `SourcePlayerCatalogAccess` 等接口已退役，旧包中的旧播放页会被忽略，登录、搜索、播放等其余能力不受影响。

`.mscs` 的完整格式与制作方法见[播放器接入规范](../../接入文档/播放器接入规范.md)，可运行的内嵌示例见 [samples/classic-player](../../samples/classic-player/README.md)。
