package moe.lolosia.vrcpanel.wheel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import moe.lolosia.keel.api.Log
import moe.lolosia.keel.api.PluginContext
import moe.lolosia.keel.api.messaging.Message
import moe.lolosia.keelxr.api.WheelDeclaration
import moe.lolosia.keelxr.api.WheelSector
import moe.lolosia.keelxr.api.WheelSlot
import moe.lolosia.keelxr.plugin.KeelXrUiPlugin
import moe.lolosia.vrcpanel.api.VrcPanelWheelChild
import moe.lolosia.vrcpanel.api.VrcPanelWheelEntry
import moe.lolosia.vrcpanel.api.VrcPanelWheelEvent
import moe.lolosia.vrcpanel.api.VrcPanelWheelMenu
import moe.lolosia.vrcpanel.engine.EngineApi
import moe.lolosia.vrcpanel.model.VrcPanelSettings
import moe.lolosia.vrcpanel.model.VrcPanelWheelRegistry
import moe.lolosia.vrcpanel.state.VrcPanelState
import vrcp.VRCP_WHEEL_CHILD_MAX
import vrcp.VRCP_WHEEL_SLOT_COUNT

/**
 * 轮盘注册表与同步服务：内置项 + 扩展插件注册项，统一在原生叠加轮盘与 `keel-xr-ui` 系统轮盘间切换。
 * 扩展项选择经 Messenger channel `vrc-panel/wheel-event` 回传给所属插件。
 */
internal class WheelService(
    private val ctx: PluginContext,
    private val state: VrcPanelState,
    private val settingsProvider: () -> VrcPanelSettings,
    private val engineProvider: () -> EngineApi?,
    private val xrHostProvider: () -> KeelXrUiPlugin?,
) {

    private data class WheelRegistryItem(
        val id: String,
        val label: String,
        val description: String,
        val icon: String,
        val action: String,
        val arg: String,
        val defaultVisible: Boolean,
        val order: Int,
        val kind: Int = 0,
        val hasSubmenu: Boolean = false,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val wheelMutex = Mutex()
    private val wheelEntries = LinkedHashMap<String, VrcPanelWheelEntry>()
    private val wheelMenus = LinkedHashMap<String, VrcPanelWheelMenu>()
    private var xrWheelErrorNoted = false
    private var xrWheelSignature = ""

    val hasXrHost: Boolean
        get() = xrHostProvider() != null

    suspend fun registerWheelEntry(entry: VrcPanelWheelEntry): String {
        val key = clipUtf8(entry.key.trim(), 120)
        if (key.isBlank() || !key.contains('.')) return "轮盘扩展项 key 需形如「插件 id.名称」"
        val owner = key.substringBefore('.')
        if (owner.isBlank() || owner == key) return "轮盘扩展项 key 缺少插件 id 前缀"
        val label = clipUtf8(entry.label.trim(), 60)
        if (label.isBlank()) return "轮盘扩展项 label 不能为空"
        return wheelMutex.withLock {
            if (key !in wheelEntries && wheelEntries.size >= WHEEL_EXTENSION_LIMIT) {
                return@withLock "轮盘扩展项已达上限（$WHEEL_EXTENSION_LIMIT 项）"
            }
            val normalized = VrcPanelWheelEntry(
                key = key,
                label = label,
                action = clipUtf8(entry.action.trim().ifBlank { "invoke" }, 60),
                arg = clipUtf8(entry.arg.trim(), 120),
                description = clipUtf8(entry.description.trim(), 120),
                icon = clipUtf8(entry.icon.trim(), 120),
                order = entry.order,
            )
            wheelEntries.remove(key)
            wheelEntries[key] = normalized
            pushWheelItemsLocked()
            Log.info("已注册轮盘扩展项：$key（$label）")
            ""
        }
    }

    suspend fun unregisterWheelEntry(key: String): String {
        val normalized = clipUtf8(key.trim(), 120)
        if (normalized.isBlank()) return ""
        wheelMutex.withLock {
            if (wheelEntries.remove(normalized) != null) {
                pushWheelItemsLocked()
                Log.info("已注销轮盘扩展项：$normalized")
            }
        }
        return ""
    }

    suspend fun updateWheelMenu(menu: VrcPanelWheelMenu): String {
        val id = clipUtf8(menu.id.trim(), 120)
        if (id.isBlank()) return "轮盘菜单 id 不能为空"
        val normalized = menu.copy(
            id = id,
            label = clipUtf8(menu.label.trim(), 60),
            description = clipUtf8(menu.description.trim(), 120),
            icon = clipUtf8(menu.icon.trim(), 120),
            children = menu.children.map { child ->
                child.copy(
                    offset = child.offset.coerceIn(-8, 8),
                    label = clipUtf8(child.label.trim(), 60),
                    description = clipUtf8(child.description.trim(), 120),
                    icon = clipUtf8(child.icon.trim(), 120),
                    action = clipUtf8(child.action.trim().ifBlank { WHEEL_ENTRY_ACTION }, 60),
                    arg = clipUtf8(child.arg.trim(), 120),
                    kind = child.kind.coerceIn(0, 1),
                )
            },
        )
        wheelMutex.withLock {
            wheelMenus[id] = normalized
            pushWheelItemsLocked()
        }
        return ""
    }

    suspend fun registry(): VrcPanelWheelRegistry = VrcPanelWheelRegistry(
        items = registryItemsLockedItems(),
    )

    suspend fun registryItems(): List<VrcPanelWheelRegistry.Item> = registryItemsLockedItems()

    /** 把轮盘槽位推给原生引擎或系统轮盘（宿主存在时改走声明式轮盘）。 */
    suspend fun push() {
        if (xrHostProvider() != null) {
            syncXrWheelDeclaration()
            return
        }
        wheelMutex.withLock { pushWheelItemsLocked() }
    }

    fun schedulePush() {
        ctx.scope.launch(ctx.dispatchers.io) { push() }
    }

    /** 把轮盘扩展项/子项的选择转发给所属插件（Messenger channel `vrc-panel/wheel-event`）。 */
    suspend fun dispatchEntry(key: String) {
        val entry = wheelMutex.withLock { wheelEntries[key] }
        val owner = key.substringBefore('.')
        if (owner.isBlank() || owner == key) {
            Log.warn("轮盘项缺少插件前缀：$key")
            return
        }
        val payload = json.encodeToString(
            VrcPanelWheelEvent.serializer(),
            VrcPanelWheelEvent(key = key, action = entry?.action ?: "invoke", arg = entry?.arg.orEmpty()),
        ).encodeToByteArray()
        runCatching {
            ctx.server.messenger.post(
                Message(target = owner, channel = WHEEL_EVENT_CHANNEL, payload = payload),
            )
        }.onFailure { Log.error("转发轮盘事件到 $owner 失败", cause = it) }
        Log.info("轮盘子项：${entry?.label ?: key} → $owner")
    }

    private suspend fun registryItemsLockedItems(): List<VrcPanelWheelRegistry.Item> = wheelMutex.withLock {
        registryItemsLocked().map { item ->
            VrcPanelWheelRegistry.Item(
                id = item.id,
                label = item.label,
                description = item.description,
                icon = item.icon,
                defaultVisible = item.defaultVisible,
            )
        }
    }

    /** 轮盘注册表：内置项 + 下游插件注册项；排序稳定（内置按预设顺序，动态按 order 与 key）。 */
    private fun registryItemsLocked(): List<WheelRegistryItem> {
        val micMuted = state.micMuted
        val muteLabel = if (micMuted) "麦克风已关闭" else "麦克风已开启"
        val muteDesc = if (micMuted) "点击开启" else "点击关闭"
        val muteIcon = if (micMuted) "bi-mic-mute" else "bi-mic"
        val builtins = listOf(
            WheelRegistryItem(
                id = "vrc-panel.mute",
                label = muteLabel,
                description = muteDesc,
                icon = muteIcon,
                action = "toggle-mute",
                arg = "",
                defaultVisible = true,
                order = 0,
            ),
            WheelRegistryItem(
                id = "vrc-panel.main-menu",
                label = "主菜单",
                description = "打开 VR 主菜单",
                icon = "bi-grid",
                action = "open-main-menu",
                arg = "",
                defaultVisible = true,
                order = 1,
            ),
            WheelRegistryItem(
                id = "vrc-panel.social",
                label = "社交",
                description = "好友与在线位置",
                icon = "bi-people",
                action = "open-route",
                arg = "vrc-panel/main?tab=friends",
                defaultVisible = true,
                order = 2,
            ),
            WheelRegistryItem(
                id = "vrc-translate.open",
                label = "实时翻译",
                description = "翻译：已关闭",
                icon = "bi-translate",
                action = WHEEL_ENTRY_ACTION,
                arg = "vrc-translate.toggle",
                defaultVisible = true,
                order = 3,
                hasSubmenu = true,
            ),
            WheelRegistryItem(
                id = "vrc-vrcft.open",
                label = "面捕设置",
                description = "面捕：关",
                icon = "bi-emoji-smile",
                action = WHEEL_ENTRY_ACTION,
                arg = "vrc-vrcft.toggle",
                defaultVisible = true,
                order = 4,
            ),
            WheelRegistryItem(
                id = "vrc-panel.outfit",
                label = "服装设置",
                description = "模型换装预设",
                icon = "bi-bag",
                action = "open-route",
                arg = "vrc-panel/main?tab=outfits",
                defaultVisible = true,
                order = 5,
            ),
        )
        val dynamic = wheelEntries.values
            .sortedWith(compareBy<VrcPanelWheelEntry>({ it.order }, { it.key }))
            .map { entry ->
                WheelRegistryItem(
                    id = entry.key,
                    label = entry.label,
                    description = entry.description,
                    icon = entry.icon.ifBlank { "bi-grid" },
                    action = WHEEL_ENTRY_ACTION,
                    arg = entry.key,
                    defaultVisible = false,
                    order = entry.order,
                )
            }
        return (builtins + dynamic).map { item ->
            val menu = wheelMenus[item.id]
            if (menu == null) {
                item
            } else {
                item.copy(
                    label = menu.label.ifBlank { item.label },
                    description = menu.description.ifBlank { item.description },
                    icon = menu.icon.ifBlank { item.icon },
                    hasSubmenu = item.hasSubmenu || menu.children.isNotEmpty(),
                )
            }
        }
    }

    private fun chosenWheelItemsLocked(): List<WheelRegistryItem> {
        val registry = registryItemsLocked().associateBy { it.id }
        val defaultItems = registry.values.filter { it.defaultVisible }.sortedBy { it.order }
        val configured = settingsProvider().wheelLayout.mapNotNull { registry[it] }
        return (configured.ifEmpty { defaultItems }).distinctBy { it.id }.take(VRCP_WHEEL_SLOT_COUNT)
    }

    /** 按用户排布（空列表 = 默认可见项自动排布）生成 8 个根扇区槽位。 */
    private fun buildWheelSlotsLocked(chosen: List<WheelRegistryItem>): List<EngineApi.WheelSlot> {
        val settings = settingsProvider()
        val slots = MutableList(VRCP_WHEEL_SLOT_COUNT) { EngineApi.WheelSlot() }
        chosen.forEachIndexed { index, item ->
            slots[index] = EngineApi.WheelSlot(
                id = item.id,
                label = item.label,
                description = item.description,
                icon = settings.wheelIcons[item.id]?.trim().orEmpty().ifBlank { item.icon },
                action = item.action,
                arg = item.arg,
                kind = item.kind,
                hasSubmenu = item.hasSubmenu || wheelMenus[item.id]?.children?.isNotEmpty() == true,
            )
        }
        return slots
    }

    private fun buildWheelChildrenLocked(chosen: List<WheelRegistryItem>): List<EngineApi.WheelChild> {
        val result = ArrayList<EngineApi.WheelChild>()
        chosen.forEachIndexed { index, item ->
            val menu = wheelMenus[item.id] ?: return@forEachIndexed
            for (child in menu.children) {
                if (result.size >= VRCP_WHEEL_CHILD_MAX) break
                val offset = child.offset.coerceIn(-8, 8)
                result += EngineApi.WheelChild(
                    parentSlot = index,
                    offset = offset,
                    kind = child.kind.coerceIn(0, 1),
                    id = "${item.id}#$offset",
                    label = clipUtf8(child.label.trim(), 60),
                    description = clipUtf8(child.description.trim(), 120),
                    icon = clipUtf8(child.icon.trim(), 120),
                    action = clipUtf8(child.action.trim().ifBlank { WHEEL_ENTRY_ACTION }, 60),
                    arg = clipUtf8(child.arg.trim(), 120),
                )
            }
        }
        return result
    }

    private fun pushWheelItemsLocked() {
        val chosen = chosenWheelItemsLocked()
        val engine = engineProvider() ?: return
        engine.setWheelSlots(buildWheelSlotsLocked(chosen))
        engine.setWheelChildren(buildWheelChildrenLocked(chosen))
    }

    /** 把 VRC Panel 自己的轮盘槽位同步到 keel-xr 系统轮盘；声明不变时不重复提交。 */
    private suspend fun syncXrWheelDeclaration() {
        val host = xrHostProvider() ?: return
        val declaration = xrWheelDeclaration()
        val signature = declaration.toString()
        if (signature == xrWheelSignature) return
        val error = try {
            host.updateWheelDeclaration(declaration)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.message ?: "更新轮盘声明失败"
        }
        if (error.isBlank()) {
            xrWheelSignature = signature
            xrWheelErrorNoted = false
        } else if (!xrWheelErrorNoted) {
            xrWheelErrorNoted = true
            Log.warn("更新轮盘声明到 keel-xr-ui 失败：$error")
        }
    }

    private fun xrWheelDeclaration(): WheelDeclaration {
        val settings = settingsProvider()
        val visible = settings.wheelEnabled
        val micMuted = state.micMuted
        val muteTitle = if (micMuted) "麦克风已关闭" else "麦克风已开启"
        return WheelDeclaration(
            pluginId = PLUGIN_ID,
            slots = listOf(
                WheelSlot(
                    id = "vrc-panel.mute",
                    title = muteTitle,
                    sector = WheelSector.RIGHT,
                    iconId = xrWheelIcon(settings, "vrc-panel.mute", if (micMuted) "mute" else "mic"),
                    order = 0,
                    visible = visible,
                    action = "toggle-mute",
                ),
                WheelSlot(
                    id = "vrc-panel.main-menu",
                    title = "主菜单",
                    iconId = xrWheelIcon(settings, "vrc-panel.main-menu", "window"),
                    order = 10,
                    visible = visible,
                    action = "open-main-menu",
                    children = listOf(
                        WheelSlot(
                            id = "vrc-panel.window",
                            title = "设置",
                            iconId = xrWheelIcon(settings, "vrc-panel.main-menu", "window"),
                            order = 0,
                            action = "open-window",
                        ),
                    ),
                ),
                WheelSlot(
                    id = "vrc-panel.social",
                    title = "社交",
                    iconId = xrWheelIcon(settings, "vrc-panel.social", "default"),
                    order = 20,
                    visible = visible,
                    action = "open-route",
                    payload = "vrc-panel/main?tab=friends",
                    children = listOf(
                        WheelSlot(
                            id = "vrc-panel.social.friends",
                            title = "好友位置",
                            iconId = xrWheelIcon(settings, "vrc-panel.social", "default"),
                            order = 0,
                            action = "open-route",
                            payload = "vrc-panel/main?tab=friends",
                        ),
                    ),
                ),
                WheelSlot(
                    id = "vrc-panel.outfit",
                    title = "服装设置",
                    iconId = xrWheelIcon(settings, "vrc-panel.outfit", "default"),
                    order = 30,
                    visible = visible,
                    action = "open-route",
                    payload = "vrc-panel/main?tab=outfits",
                ),
            ),
        )
    }

    /** 旧设置里的图标名（bootstrap 图标/TGA 路径）映射到系统轮盘的内置矢量图标 id。 */
    private fun xrWheelIcon(settings: VrcPanelSettings, slotId: String, fallback: String): String {
        val raw = settings.wheelIcons[slotId]?.trim().orEmpty().lowercase()
        if (raw.isEmpty()) return fallback
        return when {
            raw.contains("mute") -> "mute"
            raw.contains("mic") -> "mic"
            raw.contains("speaker") || raw.contains("audio") -> "speaker"
            raw.contains("refresh") || raw.contains("reset") -> "reset"
            raw.contains("grid") || raw.contains("window") -> "window"
            else -> fallback
        }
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

    companion object {
        private const val PLUGIN_ID = "vrc-panel"
        private const val WHEEL_EVENT_CHANNEL = "vrc-panel/wheel-event"
        private const val WHEEL_ENTRY_ACTION = "wheel-entry"
        private const val WHEEL_EXTENSION_LIMIT = 8
    }
}
