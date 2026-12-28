package moe.lolosia.vrcpanel.friend

import kotlin.concurrent.Volatile
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import moe.lolosia.keel.api.Log
import moe.lolosia.vrcpanel.api.VrcPanelFriendLocation
import moe.lolosia.vrcpanel.engine.EngineApi
import moe.lolosia.vrcpanel.net.VrcApi
import platform.posix.time

/**
 * 在线好友位置缓存与实例聚合（对应 VRCX 的 friend presence 机制）。
 *
 * - 首屏只拉在线/活跃好友（`offline=false`），分页交给 [VrcApi] 处理限流与退避；
 * - 世界名按需懒加载并缓存，失败时退回 worldId 占位；
 * - Pipeline 事件做增量更新，不轮询全量好友。
 */
internal class FriendService(
    private val api: VrcApi,
    private val onChanged: () -> Unit,
) {

    private data class Entry(
        val id: String,
        var displayName: String,
        var location: String = "offline",
        var travelingToLocation: String = "",
        var platform: String = "",
        var state: String = "online",
    )

    private data class GroupAcc(
        val key: String,
        val worldId: String,
        val accessLabel: String,
        val region: String,
        val special: String,
        val entries: MutableList<Entry> = mutableListOf(),
    )

    private val mutex = Mutex()
    private val friends = linkedMapOf<String, Entry>()
    private val worldNames = mutableMapOf<String, String>()
    private val worldMissing = mutableSetOf<String>()

    @Volatile
    var loading: Boolean = false

    @Volatile
    var lastError: String = ""

    @Volatile
    var lastUpdatedAt: Long = 0L

    @Volatile
    var instanceCount: Int = 0

    suspend fun clear() {
        mutex.withLock {
            friends.clear()
            worldMissing.clear()
            loading = false
            lastError = ""
            lastUpdatedAt = 0L
            instanceCount = 0
        }
        onChanged()
    }

    suspend fun onlineCount(): Int = mutex.withLock { friends.size }

    suspend fun refresh(): String {
        mutex.withLock {
            loading = true
            lastError = ""
        }
        onChanged()
        return try {
            val list = api.fetchOnlineFriends()
            val next = linkedMapOf<String, Entry>()
            for (item in list) {
                val entry = parseFriend(item) ?: continue
                next[entry.id] = entry
            }
            mutex.withLock {
                friends.clear()
                friends.putAll(next)
                loading = false
                lastError = ""
                lastUpdatedAt = time(null).toLong() * 1000L
            }
            onChanged()

            // 先让面板用 worldId 占位显示，再逐个补世界名
            val missingWorlds = mutex.withLock {
                val ids = linkedSetOf<String>()
                for (entry in friends.values) {
                    val info = LocationParser.parse(entry.location)
                    if (info.isRealInstance && info.worldId.isNotBlank() &&
                        info.worldId !in worldNames && info.worldId !in worldMissing
                    ) {
                        ids += info.worldId
                    }
                }
                ids.toList()
            }
            var changed = false
            for (worldId in missingWorlds) {
                try {
                    val world = api.fetchWorld(worldId)
                    val name = ((world?.get("name") as? JsonPrimitive)?.contentOrNull).orEmpty()
                    mutex.withLock {
                        if (name.isNotBlank()) worldNames[worldId] = name else worldMissing += worldId
                    }
                    if (name.isNotBlank()) changed = true
                } catch (e: Throwable) {
                    Log.warn("获取世界信息失败（$worldId）：${e.message ?: e::class.simpleName}")
                    mutex.withLock { worldMissing += worldId }
                }
                delay(120)
            }
            if (changed) onChanged()
            ""
        } catch (e: VrcApi.ApiException) {
            val message = e.message ?: "好友同步失败"
            Log.error("好友位置同步失败：$message", cause = e)
            mutex.withLock {
                loading = false
                lastError = message
            }
            onChanged()
            message
        } catch (e: Throwable) {
            val message = e.message ?: "好友同步失败"
            Log.error("好友位置同步失败：$message", cause = e)
            mutex.withLock {
                loading = false
                lastError = message
            }
            onChanged()
            message
        }
    }

    suspend fun applyPipelineEvent(type: String, content: JsonObject) {
        var changed = false
        mutex.withLock {
            when (type) {
                "friend-online", "friend-location" -> {
                    val entry = mergeEntry(content, "online")
                    if (entry != null) {
                        friends[entry.id] = entry
                        changed = true
                    }
                }
                "friend-active" -> {
                    val entry = mergeEntry(content, "active")
                    if (entry != null) {
                        entry.location = "offline"
                        entry.state = "active"
                        friends[entry.id] = entry
                        changed = true
                    }
                }
                "friend-offline" -> {
                    val id = stringOf(content, "userId") ?: return@withLock
                    if (friends.remove(id) != null) changed = true
                }
                "friend-update", "friend-add" -> {
                    val user = content["user"] as? JsonObject ?: content
                    val id = stringOf(user, "id") ?: stringOf(content, "userId")
                    if (id != null) {
                        val entry = mergeEntry(content, friends[id]?.state ?: "online")
                        if (entry != null) {
                            friends[entry.id] = entry
                            changed = true
                        }
                    }
                }
                "friend-delete" -> {
                    val id = stringOf(content, "userId") ?: return@withLock
                    if (friends.remove(id) != null) changed = true
                }
            }
        }
        if (changed) onChanged()
    }

    /** 在线好友位置只读快照；world 名称取已缓存值，未取到时退回 worldId。 */
    suspend fun snapshot(): List<VrcPanelFriendLocation> = mutex.withLock {
        friends.values.map { entry ->
            val info = LocationParser.parse(entry.location)
            VrcPanelFriendLocation(
                id = entry.id,
                displayName = entry.displayName,
                location = entry.location,
                worldId = info.worldId,
                worldName = if (info.worldId.isBlank()) "" else worldNames[info.worldId] ?: info.worldId,
                instanceId = info.instanceId,
                platform = entry.platform,
                state = entry.state,
                travelingToLocation = entry.travelingToLocation,
            )
        }.sortedBy { it.displayName }
    }

    suspend fun buildRows(): List<EngineApi.Row> = mutex.withLock {
        val groups = linkedMapOf<String, GroupAcc>()
        for (entry in friends.values) {
            val parsed = LocationParser.parse(entry.location)
            val special: String
            val key: String
            when {
                parsed.isPrivate -> {
                    special = "private"
                    key = "private"
                }
                parsed.isTraveling -> {
                    special = "traveling"
                    key = "traveling"
                }
                parsed.isOffline || parsed.worldId.isBlank() -> {
                    special = "active"
                    key = "active"
                }
                else -> {
                    special = ""
                    key = entry.location.trim()
                }
            }
            val group = groups.getOrPut(key) {
                GroupAcc(
                    key = key,
                    worldId = if (special.isEmpty()) parsed.worldId else "",
                    accessLabel = parsed.accessLabel,
                    region = parsed.region,
                    special = special,
                )
            }
            group.entries += entry
        }

        instanceCount = groups.values.count { it.special.isEmpty() }
        val ordered = groups.values.sortedWith(
            compareBy<GroupAcc> { if (it.special.isEmpty()) 0 else 1 }
                .thenByDescending { it.entries.size }
                .thenBy { it.key },
        )
        val rows = mutableListOf<EngineApi.Row>()
        for (group in ordered) {
            val count = group.entries.size
            val title: String
            val meta: String
            when (group.special) {
                "private" -> {
                    title = "私人房间"
                    meta = "私有实例 · 不可直接加入 · $count 位好友"
                }
                "traveling" -> {
                    title = "旅行中"
                    meta = "正在切换世界 · $count 位好友"
                }
                "active" -> {
                    title = "在线（未进入世界）"
                    meta = "网页 / 其他平台在线 · $count 位好友"
                }
                else -> {
                    title = worldNames[group.worldId]?.takeIf { it.isNotBlank() } ?: group.worldId
                    val parts = mutableListOf<String>()
                    if (group.accessLabel.isNotBlank()) parts += group.accessLabel
                    if (group.region.isNotBlank()) parts += group.region.uppercase()
                    parts += "$count 位好友"
                    meta = parts.joinToString(" · ")
                }
            }
            val names = group.entries.map { it.displayName }.distinct()
            val shown = if (names.size <= 6) {
                names.joinToString("、")
            } else {
                names.take(6).joinToString("、") + " 等 ${names.size} 位"
            }
            val ownerId = group.entries.firstOrNull()?.id.orEmpty()
            rows += EngineApi.Row(
                key = clipUtf8(group.key, 191),
                title = clipUtf8(title, 191),
                meta = clipUtf8(meta, 191),
                friends = clipUtf8("好友：$shown", 255),
                primaryAction = "join",
                primaryLabel = "加入",
                secondaryAction = "request-invite",
                secondaryLabel = "求邀",
                secondaryArg = clipUtf8(ownerId, 191),
            )
        }
        rows
    }

    private fun mergeEntry(content: JsonObject, defaultState: String): Entry? {
        val user = content["user"] as? JsonObject
        val id = stringOf(content, "userId") ?: stringOf(user, "id") ?: stringOf(content, "id") ?: return null
        val existing = friends[id]
        val entry = existing ?: Entry(id = id, displayName = id)
        val presence = (user?.get("presence") as? JsonObject) ?: (content["presence"] as? JsonObject)
        entry.displayName = stringOf(user, "displayName") ?: stringOf(content, "displayName") ?: entry.displayName
        entry.platform = stringOf(content, "platform") ?: stringOf(user, "platform") ?: entry.platform
        entry.location = stringOf(content, "location")
            ?: stringOf(user, "location")
            ?: presenceLocation(presence)
            ?: entry.location
        entry.travelingToLocation = stringOf(content, "travelingToLocation")
            ?: stringOf(user, "travelingToLocation")
            ?: presenceTraveling(presence)
            ?: entry.travelingToLocation
        entry.state = defaultState
        return entry
    }

    private fun parseFriend(item: JsonObject): Entry? {
        val id = stringOf(item, "id") ?: return null
        val presence = item["presence"] as? JsonObject
        val platform = stringOf(item, "platform") ?: stringOf(presence, "platform").orEmpty()
        val location = stringOf(item, "location") ?: presenceLocation(presence) ?: "offline"
        val traveling = stringOf(item, "travelingToLocation") ?: presenceTraveling(presence).orEmpty()
        val state = if (location == "offline") "active" else "online"
        return Entry(
            id = id,
            displayName = stringOf(item, "displayName") ?: id,
            location = location,
            travelingToLocation = traveling,
            platform = platform,
            state = state,
        )
    }

    private fun presenceLocation(presence: JsonObject?): String? {
        if (presence == null) return null
        val world = stringOf(presence, "world") ?: return null
        if (world.isBlank()) return null
        if (world == "offline" || world == "private" || world == "traveling") return world
        val instance = stringOf(presence, "instance").orEmpty()
        return if (instance.isBlank()) world else "$world:$instance"
    }

    private fun presenceTraveling(presence: JsonObject?): String? {
        if (presence == null) return null
        val world = stringOf(presence, "travelingToWorld") ?: return null
        if (world.isBlank()) return null
        val instance = stringOf(presence, "travelingToInstance").orEmpty()
        return if (instance.isBlank()) world else "$world:$instance"
    }

    private fun stringOf(obj: JsonObject?, key: String): String? {
        val value = obj?.get(key) as? JsonPrimitive ?: return null
        if (value is kotlinx.serialization.json.JsonNull) return null
        return value.contentOrNull?.takeIf { it.isNotEmpty() }
    }

    private fun clipUtf8(text: String, maxBytes: Int): String {
        val bytes = text.encodeToByteArray()
        if (bytes.size <= maxBytes) return text
        var end = 0
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            val pair = ch.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()
            val byteCount = when {
                pair -> 4
                ch.code < 0x80 -> 1
                ch.code < 0x800 -> 2
                else -> 3
            }
            if (end + byteCount > maxBytes) break
            end += byteCount
            index += if (pair) 2 else 1
        }
        return text.substring(0, index)
    }
}
