# 第三方组件说明（THIRD-PARTY-NOTICES）

本仓库不包含以下第三方项目的源码，仅在运行时/构建时以外部依赖或用户本机安装的形式使用。

| 项目 | 用途 | 许可证 | 官网 / 仓库 | 接入方式 |
| --- | --- | --- | --- | --- |
| VRCFaceTracking (VRCFT) | 表情追踪运行时与 OSC 数据源（`vrc-vrcft` 把其运行时嵌入 `.keel` 并由插件启动） | Apache-2.0 | https://github.com/benaclejames/VRCFaceTracking | 构建时由 `tools/thirdparty/fetch-vrcft.ps1` 按 `tools/thirdparty/vrcft.json` 下载官方 MSIX 并校验 SHA-256，解压到 `.cache/thirdparty/vrcft/5.1.1.0/runtime` 后复制进插件资源 `resources/vrcft/` |

- 固定版本：VRCFaceTracking **5.1.1.0**（官方自包含 MSIX，内含 .NET 7 与 Windows App SDK 运行时；67,074,035 字节）。
  - 下载地址：`https://github.com/benaclejames/VRCFaceTracking/releases/download/5.1.1.0/VRCFaceTracking_5.1.1.0_x64.msix`
  - SHA-256：`ecca131ff8218612fffa0d3d9f6b3dd95fa1ae98de786914f2935d5a191acc49`
- 本仓不提交上游源码或二进制；插件运行时把内嵌运行时释放到 Keel 的插件资源缓存目录并启动；追踪模块（Pico4SAFT 等）与 `LocalSettings.json` 仍使用 `%APPDATA%\VRCFaceTracking`，由内嵌 VRCFT 自行加载。
- 插件分配 VRCFT 的 OSC 端口时只临时改写其 `LocalSettings.json` 的 `OSCOutPort` / `OSCInPort` / `OSCAddress`，停止时恢复原值。
