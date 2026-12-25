package moe.lolosia.vrcft.model

import kotlinx.serialization.Serializable

/** 官方模块库里的一个追踪模块（对应 VRCFaceTracking.Core.Models.InstallableTrackingModule）。 */
@Serializable
data class VrcftRegistryModule(
    val moduleId: String = "",
    val moduleName: String = "",
    val authorName: String = "",
    val version: String = "",
    val lastUpdated: String = "",
    val downloads: Int = 0,
    val ratings: Int = 0,
    val rating: Float = 0f,
    val moduleDescription: String = "",
    val usageInstructions: String = "",
    val modulePageUrl: String = "",
    val downloadUrl: String = "",
    /** 对应 InstallState：0 未安装，1 已安装，2 可更新，3 等待重启。 */
    val installationState: Int = 0,
    /** 本地模块（不在官方列表里）或 Legacy 模块。 */
    val local: Boolean = false,
)

/** 官方模块库页面状态；由宿主 RegistryBridge 写文件、插件解析后提供给界面。 */
@Serializable
data class VrcftRegistryState(
    val loading: Boolean = true,
    val error: String = "",
    val message: String = "",
    val modules: List<VrcftRegistryModule> = emptyList(),
)
