package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * VRC Panel 当前使用中的模型信息（只读）。
 *
 * @property id 当前模型 id；优先来自 OSC `/avatar/change`，缺失时回退到 `/auth/user` 的 `currentAvatar`
 * @property name 模型显示名（来自 VRChat 生成的 OSC 参数配置；配置缺失时为空）
 * @property imageUrl 模型缩略图地址（来自当前用户资料；未知时为空）
 * @property tags 模型标签（来自当前用户资料）
 * @property source 当前模型 id 的来源：`osc` / `api` / 空串（未知）
 * @property paramCount OSC 参数数量；未知时为 -1
 * @property oscConfigAvailable 是否已加载到该模型的 OSC 参数配置
 */
@PublicApi
@Serializable
data class VrcPanelAvatarInfo(
    val id: String = "",
    val name: String = "",
    val imageUrl: String = "",
    val tags: List<String> = emptyList(),
    val source: String = "",
    val paramCount: Int = -1,
    val oscConfigAvailable: Boolean = false,
)
