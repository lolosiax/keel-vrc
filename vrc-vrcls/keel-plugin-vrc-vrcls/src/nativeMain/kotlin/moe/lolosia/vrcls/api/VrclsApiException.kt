package moe.lolosia.vrcls.api

/**
 * VRCLS 接口调用失败；[status] 为 HTTP 状态码，0 表示传输层错误（DNS/代理/超时等）。
 *
 * [requestId] 来自响应头 `X-Request-ID`，只写入插件日志，不包含任何令牌或密码。
 */
internal class VrclsApiException(
    val status: Int,
    message: String,
    val requestId: String = "",
) : Exception(message)
