# 经典播放器示例音源包

独立编译的最小播放器样例音源模块（`:samples:classic-player`），只使用公开 SDK，不引用宿主内部类或资源，也不进入宿主的正式包。

## 内容

- **音源清单内嵌播放器**：`src/main/assets/musicone-source.json` 的 `players` 声明一个播放器条目，`asset` 指向随包生成的 `players/classic.mscs`。不写任何播放页接口，播放页管理与设置全部由宿主复用现有 `.mscs` 流程。
- **纯数据方案源文件**：`src/main/player/manifest.json`（`format=musicone-player`、`schemaVersion=1`，`layouts.phonePortrait.elements` 全部为比例坐标）。构建任务 `packagePlayerPreset` 把它压成 `.mscs` 并放进 `assets/players/classic.mscs`；格式见[播放器接入规范](../../接入文档/播放器接入规范.md)。
- 包内不提供曲库、账号或真实音频，能力列表为空。最低宿主版本为 `minHostVersionCode=8`（`0.4.2-杨枝甘露`）。

## 构建与测试

根工程已包含 `:samples:classic-player` 时可直接执行模块任务。也可独立构建（`sourceSdk` 指向配套 SDK AAR）：

```powershell
.\gradlew.bat -p samples/classic-player -PsourceSdk=<source-sdk-debug.aar> testDebugUnitTest
.\gradlew.bat -p samples/classic-player -PsourceSdk=<source-sdk-debug.aar> packageDebugSource
```

产物为 `build/outputs/source-packs/debug/classic-player-0.1.mscm`。示例包仅在本地验证中使用调试签名，不参与正式分发。

## 验证重点

单元测试核对分发清单与入口声明的身份一致、`players` 指向内嵌 `.mscs`、`.mscs` 根目录含合法 `manifest.json` 且元素使用比例坐标。真实设备上的样式选择、开合与三形态适配仍需在宿主内按播放器规范人工验收。
