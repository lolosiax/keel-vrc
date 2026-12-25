package moe.lolosia.vrcft.plugin

import moe.lolosia.vrcpanel.api.VrcPanelOscKind
import moe.lolosia.vrcpanel.api.VrcPanelOscMessage

/**
 * 解析 VRCFT 发来的 OSC 数据包：支持单条消息与 `#bundle`（含嵌套）。
 * 只保留 `/avatar/parameters/` 下的单值参数；多值结构消息与其它地址一律忽略。
 */
internal object OscPacket {

    private const val PARAMETER_PREFIX = "/avatar/parameters/"
    private const val BUNDLE_TAG = "#bundle"

    fun parse(bytes: ByteArray): List<VrcftOscPacket> {
        val out = ArrayList<VrcftOscPacket>()
        parseElement(bytes, 0, bytes.size, out)
        return out
    }

    private fun parseElement(bytes: ByteArray, from: Int, until: Int, out: MutableList<VrcftOscPacket>) {
        if (until - from < 4) return
        val cursor = Cursor(bytes, from, until)
        if (cursor.peekString() == BUNDLE_TAG) {
            // bundle 头：8 字节 tag（含 NUL 与补齐）+ 8 字节 time tag，之后是若干「4 字节长度 + 元素」
            var offset = from + 16
            while (offset + 4 <= until) {
                val size = readBigEndianInt(bytes, offset)
                offset += 4
                if (size <= 0 || offset + size > until) break
                parseElement(bytes, offset, offset + size, out)
                offset += size
            }
            return
        }
        val message = parseMessage(cursor) ?: return
        val raw = if (from == 0 && until == bytes.size) bytes else bytes.copyOfRange(from, until)
        out += VrcftOscPacket(message, raw)
    }

    private fun parseMessage(cursor: Cursor): VrcPanelOscMessage? {
        val address = cursor.readString() ?: return null
        if (!address.startsWith(PARAMETER_PREFIX)) return null
        val tags = cursor.readString() ?: return null
        // VRChat 参数都是单值；多值（例如 eye gaze 的 Vector2）不属于参数通道
        if (tags.length != 2 || tags[0] != ',') return null
        return when (tags[1]) {
            'i' -> cursor.readInt()?.let { VrcPanelOscMessage(address, VrcPanelOscKind.INT, intValue = it) }
            'f' -> cursor.readInt()?.let {
                VrcPanelOscMessage(address, VrcPanelOscKind.FLOAT, floatValue = Float.fromBits(it))
            }
            'T' -> VrcPanelOscMessage(address, VrcPanelOscKind.BOOL, boolValue = true)
            'F' -> VrcPanelOscMessage(address, VrcPanelOscKind.BOOL, boolValue = false)
            's' -> cursor.readString()?.let {
                VrcPanelOscMessage(address, VrcPanelOscKind.STRING, stringValue = it)
            }
            else -> null
        }
    }

    private fun readBigEndianInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    /** 以元素起点 [base] 为基准读取 OSC 字符串与整数（补齐按相对起点的 4 字节边界计算）。 */
    private class Cursor(
        private val bytes: ByteArray,
        private val base: Int,
        private val until: Int,
    ) {
        private var offset = base

        fun peekString(): String? {
            val end = findNul(offset) ?: return null
            return bytes.decodeToString(offset, end)
        }

        fun readString(): String? {
            val end = findNul(offset) ?: return null
            val text = bytes.decodeToString(offset, end)
            val next = end + 1
            offset = base + (((next - base) + 3) and 3.inv())
            return text
        }

        fun readInt(): Int? {
            if (offset + 4 > until) return null
            val value = readBigEndianInt(bytes, offset)
            offset += 4
            return value
        }

        private fun findNul(start: Int): Int? {
            if (start >= until) return null
            var index = start
            while (index < until && bytes[index] != 0.toByte()) index++
            return if (index < until) index else null
        }
    }
}
