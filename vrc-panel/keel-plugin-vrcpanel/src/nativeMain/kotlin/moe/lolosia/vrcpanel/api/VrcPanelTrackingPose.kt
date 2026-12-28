package moe.lolosia.vrcpanel.api

import kotlinx.serialization.Serializable
import moe.lolosia.keel.api.annotation.PublicApi

/**
 * VRChat 经 OSCQuery 只读输出的单个 VR 系统位姿（`/tracking/vrsystem/<部位>/pose`）。
 *
 * 坐标语义按 VRChat 客户端实测（未在官方文档中承诺，随客户端版本可能变化）：
 * - 坐标系为 VRChat 世界坐标（Unity 左手系：+X 右、+Y 上、+Z 前）；
 * - 位置单位为米（含身高校准与头像缩放带来的 tracking scale）；
 * - 欧拉角单位为度，内部按 ZXY 顺序转四元数：+X 俯、+Y 右偏航、+Z 左滚。
 */
@PublicApi
@Serializable
data class VrcPanelTrackingPose(
    val x: Double = 0.0,
    val y: Double = 0.0,
    val z: Double = 0.0,
    val eulerX: Double = 0.0,
    val eulerY: Double = 0.0,
    val eulerZ: Double = 0.0,
)
