package moe.lolosia.vrcpanel.plugin

/**
 * OSCQuery 的 DNS-SD 记录编解码：只实现 VRChat 发现应用所需的最小集合。
 *
 * 暴露两个服务实例（`_oscjson._tcp.local` 指向 HTTP 端口，`_osc._udp.local` 指向 OSC 接收端口），
 * 共用同一个主机名与 A 记录（127.0.0.1）；消息采用标准 DNS 报文，名称不做压缩。
 */
internal object OscQueryDns {

    const val SERVICE_HTTP = "_oscjson._tcp.local"
    const val SERVICE_OSC = "_osc._udp.local"
    private const val SERVICE_ENUM = "_services._dns-sd._udp.local"
    private const val TYPE_A = 1
    private const val TYPE_PTR = 12
    private const val TYPE_TXT = 16
    private const val TYPE_SRV = 33
    private const val TYPE_ANY = 255
    private const val CLASS_IN = 1
    private const val CLASS_IN_FLUSH = 0x8001
    private const val TTL_SECONDS = 120

    data class Question(val name: String, val type: Int)

    /** 解析查询包的问题区；响应包或畸形包返回空列表。 */
    fun parseQuestions(packet: ByteArray): List<Question> {
        if (packet.size < 12) return emptyList()
        val flags = readU16(packet, 2)
        if ((flags and 0x8000) != 0) return emptyList()
        val qdCount = readU16(packet, 4).coerceAtMost(16)
        val out = ArrayList<Question>(qdCount)
        var offset = 12
        repeat(qdCount) {
            val parsed = readName(packet, offset) ?: return out
            val name = parsed.first
            offset = parsed.second
            if (offset + 4 > packet.size) return out
            val type = readU16(packet, offset)
            offset += 4
            out += Question(name, type)
        }
        return out
    }

    /** 查询是否在问本服务公开的记录（服务类型 PTR、实例 SRV/TXT、主机 A 或 ANY）。 */
    fun matches(questions: List<Question>, instance: String, host: String): Boolean {
        val inst = instance.lowercase()
        val httpInstance = "$inst.$SERVICE_HTTP"
        val oscInstance = "$inst.$SERVICE_OSC"
        val hostName = host.trimEnd('.').lowercase()
        return questions.any { question ->
            val name = question.name.trimEnd('.').lowercase()
            when (question.type) {
                TYPE_PTR -> name == SERVICE_HTTP || name == SERVICE_OSC || name == SERVICE_ENUM
                TYPE_SRV, TYPE_TXT -> name == httpInstance || name == oscInstance
                TYPE_A -> name == hostName
                TYPE_ANY -> name == SERVICE_HTTP || name == SERVICE_OSC || name == SERVICE_ENUM ||
                    name == httpInstance || name == oscInstance || name == hostName
                else -> false
            }
        }
    }

    /** 构建包含全部记录的响应包：两个服务 PTR/SRV/TXT 与主机 A，共 7 条答案。 */
    fun buildResponse(instance: String, host: String, httpPort: Int, oscPort: Int): ByteArray {
        val httpInstance = "$instance.$SERVICE_HTTP"
        val oscInstance = "$instance.$SERVICE_OSC"
        val txtStrings = listOf(
            "txtvers=1",
            "ver=1.0",
            "NAME=$instance",
            "OSC_IP=127.0.0.1",
            "OSC_PORT=$oscPort",
            "OSC_TRANSPORT=UDP",
        )
        val sink = Sink()
        sink.u16(0)
        sink.u16(0x8400)
        sink.u16(0)
        sink.u16(7)
        sink.u16(0)
        sink.u16(0)

        writePtr(sink, SERVICE_HTTP, httpInstance)
        writeSrv(sink, httpInstance, host, httpPort)
        writeTxt(sink, httpInstance, txtStrings)
        writePtr(sink, SERVICE_OSC, oscInstance)
        writeSrv(sink, oscInstance, host, oscPort)
        writeTxt(sink, oscInstance, txtStrings)
        writeA(sink, host, byteArrayOf(127, 0, 0, 1))
        return sink.toByteArray()
    }

    private fun writePtr(sink: Sink, owner: String, target: String) {
        val rdata = Sink()
        encodeName(rdata, target)
        writeRecord(sink, owner, TYPE_PTR, CLASS_IN, rdata)
    }

    private fun writeSrv(sink: Sink, owner: String, target: String, port: Int) {
        val rdata = Sink()
        rdata.u16(0)
        rdata.u16(0)
        rdata.u16(port)
        encodeName(rdata, target)
        writeRecord(sink, owner, TYPE_SRV, CLASS_IN_FLUSH, rdata)
    }

    private fun writeTxt(sink: Sink, owner: String, strings: List<String>) {
        val rdata = Sink()
        for (text in strings) {
            val bytes = text.encodeToByteArray()
            if (bytes.size > 255) continue
            rdata.u8(bytes.size)
            rdata.bytes(bytes)
        }
        writeRecord(sink, owner, TYPE_TXT, CLASS_IN_FLUSH, rdata)
    }

    private fun writeA(sink: Sink, owner: String, address: ByteArray) {
        val rdata = Sink()
        rdata.bytes(address)
        writeRecord(sink, owner, TYPE_A, CLASS_IN_FLUSH, rdata)
    }

    private fun writeRecord(sink: Sink, owner: String, type: Int, clazz: Int, rdata: Sink) {
        encodeName(sink, owner)
        sink.u16(type)
        sink.u16(clazz)
        sink.u32(TTL_SECONDS.toLong())
        val bytes = rdata.toByteArray()
        sink.u16(bytes.size)
        sink.bytes(bytes)
    }

    private fun encodeName(sink: Sink, name: String) {
        for (label in name.split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.encodeToByteArray()
            sink.u8(bytes.size)
            sink.bytes(bytes)
        }
        sink.u8(0)
    }

    private fun readU16(packet: ByteArray, offset: Int): Int =
        ((packet[offset].toInt() and 0xFF) shl 8) or (packet[offset + 1].toInt() and 0xFF)

    /** 读取可能带压缩指针的域名；返回（小写、无尾点的名称，消耗到的偏移）。 */
    private fun readName(packet: ByteArray, start: Int): Pair<String, Int>? {
        val labels = ArrayList<String>()
        var offset = start
        var consumed = -1
        var jumps = 0
        while (offset in packet.indices) {
            val length = packet[offset].toInt() and 0xFF
            if (length == 0) {
                if (consumed < 0) consumed = offset + 1
                break
            }
            if ((length and 0xC0) == 0xC0) {
                if (offset + 1 >= packet.size) return null
                if (consumed < 0) consumed = offset + 2
                offset = ((length and 0x3F) shl 8) or (packet[offset + 1].toInt() and 0xFF)
                jumps += 1
                if (jumps > 16) return null
                continue
            }
            if (length > 63 || offset + 1 + length > packet.size) return null
            labels += packet.decodeToString(offset + 1, offset + 1 + length)
            offset += 1 + length
        }
        val name = labels.joinToString(".").lowercase()
        return name to (if (consumed >= 0) consumed else offset)
    }

    private class Sink {
        private var buffer = ByteArray(256)
        private var length = 0

        fun u8(value: Int) {
            ensure(1)
            buffer[length++] = value.toByte()
        }

        fun u16(value: Int) {
            ensure(2)
            buffer[length++] = (value ushr 8).toByte()
            buffer[length++] = value.toByte()
        }

        fun u32(value: Long) {
            ensure(4)
            buffer[length++] = (value ushr 24).toByte()
            buffer[length++] = (value ushr 16).toByte()
            buffer[length++] = (value ushr 8).toByte()
            buffer[length++] = value.toByte()
        }

        fun bytes(value: ByteArray) {
            ensure(value.size)
            value.copyInto(buffer, length)
            length += value.size
        }

        fun toByteArray(): ByteArray = buffer.copyOf(length)

        private fun ensure(extra: Int) {
            if (length + extra <= buffer.size) return
            var size = buffer.size
            while (size < length + extra) size *= 2
            buffer = buffer.copyOf(size)
        }
    }
}
