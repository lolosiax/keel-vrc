package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * 最近一次收到的 VRChat VR 系统位姿快照。
 *
 * 数据来自 VRChat OSCQuery 输出的 `/tracking/vrsystem/head/pose` 与左右手腕位姿，已按 VRChat 世界坐标给出；
 * [updatedAtMillis] 为最近一次收到位姿时的本机时间（毫秒）；尚未收到时各部位为 null。
 */
@PublicApi
@Serializable
data class VrcPanelTrackingState(
    val head: VrcPanelTrackingPose? = null,
    val leftWrist: VrcPanelTrackingPose? = null,
    val rightWrist: VrcPanelTrackingPose? = null,
    val updatedAtMillis: Long = 0L,
)
