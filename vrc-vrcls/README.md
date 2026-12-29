<div align="center">

<img src="../assets/icons/vrc-vrcls.svg" width="96" alt="vrc-vrcls" />

# vrc-vrcls

**VoiceLinkVR（VRCLS）的 Keel 插件迁移版**

</div>

`vrc-vrcls` 是强依赖 `vrc-panel` 的独立 Keel 插件，在 keel-xr-ui 声明式界面中提供 VoiceLinkVR 文本翻译、账号与额度、用量明细和 VRChat Chatbox 输出。界面布局与文案对齐 VRCLS 原版（`MainWindow` / `TranslationTab` / `VrIntegrationTab` / `UserCenterTab`），协议按 VoiceLinkVR V2 HTTP 用户指南实现。

## 当前功能

- **主界面**：连接状态、麦克风 / 监听音频开关（偏好持久化）、字幕记录流（原文 + 最多 3 个目标语言）、文本输入翻译并发送。
- **翻译**：Base URL（默认 `https://www.voicelinkvr.top`）、HTTP 代理、识别语言（`auto`）、第一 / 第二 / 第三目标语言（不启用为 `none`）、过滤 Emoji、主界面显示过滤。
- **VR 集成**：VRChat Chatbox 发送开关、消息模板（`{original}`、`{translatedText}`、`{translatedText2}`、`{translatedText3}`、`{text}`）、Chatbox 提示音、暂停向 VRChat 发送；经 vrc-panel 的 OSC 通道发送。
- **用户中心**：账号登录 / 测试连接、访客试用、退出登录、刷新账户状态、自定义接口 Base URL；今日剩余 / 总额度、加油包余额、账户有效期；起止日期选择与用量表格（日期 / 成功请求 / 日上限 / 日剩余）。
- **认证与网络**：WinHTTP 直连或代理；`login` / `guest` / `refresh`（轮换 refresh token）/ `me` / `logout`；401 自动刷新并重放一次；403 / 429 / 430 错误提示。
- **VR 窗口**：注册桌面主面板页面 `vrc-vrcls/main` 与 VR 悬浮窗 `vrc-vrcls.main`，并在 keel-xr 系统轮盘注册 `VRCLS` 条目（主界面 / 翻译 / VR集成 / 用户中心）。

## 凭据与隐私

- 账号密码只用于当次登录请求，不写入配置、不落盘、不写日志。
- 登录 / 访客令牌保存在插件数据目录，使用 Windows DPAPI 加密（`vrcls-auth.bin`）；配置 section `vrcls` 不含令牌与密码。
- 日志只输出状态与错误摘要，不打印 token、密码或长文本内容。

## 构建与运行

```powershell
# 编译
.\gradlew.bat :vrc-vrcls:core:compileKotlinMetadata :vrc-vrcls:keel-plugin-vrc-vrcls:compileKotlinMingwX64

# 打包（build/keel/keel-plugin-vrc-vrcls-0.1.0.keel）
.\gradlew.bat :vrc-vrcls:keel-plugin-vrc-vrcls:keelPackage

# 开发启动（带声明式 UI / 系统轮盘 / 虚拟键盘 IME 宿主）
.\gradlew.bat :vrc-panel:keel-plugin-vrcpanel:keelRun "-Pkeel.run.xrUi=true"
```

## 已知限制

- 当前为 P1（文本链路）：麦克风 / 系统音频采集、语音识别 / 语音翻译、TTS、声音克隆、图片文字翻译与热键尚未迁移；麦克风 / 监听音频开关目前只保存偏好。
- 翻译记录仅保存在内存，进程重启后清空。
- 虚拟键盘与中文输入法由 `keel-xr-ui` 宿主提供（`keel_xr_ime_host.dll`）。
