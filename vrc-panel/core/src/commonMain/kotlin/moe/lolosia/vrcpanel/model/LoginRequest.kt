package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 登录请求：账号密码只在内存里用于 Basic Auth，不写入配置或日志。 */
@Serializable
data class LoginRequest(
    val username: String = "",
    val password: String = "",
)
