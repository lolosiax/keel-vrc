package moe.lolosia.vrcpanel.model

import kotlinx.serialization.Serializable

/** 两步验证请求；[method] 取 `totp` / `otp` / `emailOtp`。 */
@Serializable
data class TwoFactorRequest(
    val code: String = "",
    val method: String = "totp",
)
