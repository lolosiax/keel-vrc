package moe.lolosia.vrcft.model

import kotlinx.serialization.Serializable

/** 控制面板展示的运行快照。 */
@Serializable
data class VrcftSnapshot(
    val enabled: Boolean = false,
    /** VRC Panel 的 @PublicApi 是否可用（vrc-panel 未启用时为 false）。 */
    val panelAvailable: Boolean = false,
    /** 当前 VRChat 模型 id（来自 VRC Panel 的 `/avatar/change`）。 */
    val avatarId: String = "",
    val status: String = "",
    val lastError: String = "",
    /** 是否正在自动下载/安装 .NET 运行时。 */
    val provisioning: Boolean = false,
    /** 运行时准备阶段的展示文案（下载/校验/安装）。 */
    val provisioningMessage: String = "",
    /** 运行时准备进度 0..100；-1 表示未知。 */
    val provisioningProgress: Int = -1,
    /** 当前使用的 .NET 运行时描述（系统安装或本地下载），未检测到为空或提示文案。 */
    val dotnetRuntime: String = "",
    /** 内嵌 VRCFT 进程是否在运行。 */
    val runtimeRunning: Boolean = false,
    /** 内嵌 VRCFT 进程 PID（未运行时为 0）。 */
    val runtimePid: Int = 0,
    /** VRCFT OSC 接收端口是否已成功监听。 */
    val listening: Boolean = false,
    /** 实际监听的 UDP 端口（由插件自动分配）。 */
    val listenPort: Int = 0,
    /** 启动以来收到的数据包数（含 bundle 与单条消息）。 */
    val packetsReceived: Long = 0,
    /** 距离上一个数据包的毫秒数；-1 表示尚未收到任何数据。 */
    val lastPacketAgeMs: Long = -1,
    /** 已见过的不同参数数量。 */
    val parameterCount: Int = 0,
    /** 已解析的参数消息总数。 */
    val parametersReceived: Long = 0,
    /** 已经由 VRC Panel OSC 通道成功发出的参数消息总数。 */
    val parametersForwarded: Long = 0,
    /** 最近更新的参数摘要（形如 `EyeLidLeft=0.42`），最新的在最后。 */
    val recentParameters: List<String> = emptyList(),
    /** 当前全部参数（按名称排序），用于参数页表格。 */
    val parameters: List<VrcftParameterValue> = emptyList(),
    /** 最近日志（插件事件 + VRCFT 运行时日志尾部）。 */
    val logs: List<String> = emptyList(),
    /** 宿主已加载的追踪模块（来自 host-status.json）。 */
    val modules: List<VrcftModuleStatus> = emptyList(),
    /** 是否已读到宿主写出的结构化状态（区分“尚未写出”与“确实没有模块”）。 */
    val hostStatusReady: Boolean = false,
    /** 追踪是否激活（眼追或面捕模块已初始化）。 */
    val trackingActive: Boolean = false,
    /** 眼追是否激活。 */
    val eyeTrackingActive: Boolean = false,
    /** 表情/面捕是否激活。 */
    val faceTrackingActive: Boolean = false,
    /** 追踪模块自带的图片（模块名 → base64 PNG），对应原生主页卡片左侧的 StaticImages。 */
    val moduleImages: Map<String, String> = emptyMap(),
    /** 官方模块库列表与安装状态。 */
    val registry: VrcftRegistryState = VrcftRegistryState(),
)
