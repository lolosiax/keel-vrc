package moe.lolosia.vrcls.time

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.windows.GetLocalTime
import platform.windows.SYSTEMTIME

/** 本机时间标签（`HH:mm:ss`，用于翻译记录展示）。 */
@OptIn(ExperimentalForeignApi::class)
internal object VrclsClock {

    fun timeLabel(): String = memScoped {
        val time = alloc<SYSTEMTIME>()
        GetLocalTime(time.ptr)
        buildString {
            append(time.wHour.toString().padStart(2, '0'))
            append(':')
            append(time.wMinute.toString().padStart(2, '0'))
            append(':')
            append(time.wSecond.toString().padStart(2, '0'))
        }
    }
}
