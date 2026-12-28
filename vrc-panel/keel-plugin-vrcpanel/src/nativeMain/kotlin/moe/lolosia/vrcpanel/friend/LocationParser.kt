package moe.lolosia.vrcpanel.friend

/**
 * VRChat location 解析（移植 VRCX `parseLocation` 的字段拆分规则）。
 *
 * location 形如 `wrld_xxx:12345~private(usr_xxx)~canRequestInvite~region(jp)`，
 * 这里只做纯字符串解析，不访问网络。
 */
internal object LocationParser {

    data class Info(
        val raw: String,
        val worldId: String = "",
        val instanceId: String = "",
        val accessType: String = "public",
        val accessLabel: String = "公开",
        val region: String = "",
        val isOffline: Boolean = false,
        val isPrivate: Boolean = false,
        val isTraveling: Boolean = false,
        val isRealInstance: Boolean = false,
    )

    fun parse(location: String): Info {
        var tag = location.trim()
        if (tag.isEmpty()) return Info(raw = location, isOffline = true)
        if (tag == "offline" || tag == "offline:offline") {
            return Info(raw = location, isOffline = true, accessLabel = "离线")
        }
        if (tag == "private" || tag == "private:private") {
            return Info(raw = location, isPrivate = true, accessLabel = "私人")
        }
        if (tag == "traveling" || tag == "traveling:traveling") {
            return Info(raw = location, isTraveling = true, accessLabel = "旅行中")
        }
        if (tag.startsWith("local")) {
            return Info(raw = location, accessLabel = "本地")
        }

        val shortNameQualifier = "&shortName="
        val shortIndex = tag.indexOf(shortNameQualifier)
        if (shortIndex >= 0) tag = tag.substring(0, shortIndex)

        var worldId = ""
        var instancePart = ""
        val separator = tag.indexOf(':')
        if (separator >= 0) {
            worldId = tag.substring(0, separator)
            instancePart = tag.substring(separator + 1)
        } else {
            worldId = tag
        }

        var hiddenId: String? = null
        var privateId: String? = null
        var friendsId: String? = null
        var groupId: String? = null
        var groupAccessType: String? = null
        var region = ""
        var canRequestInvite = false
        var instanceName = ""

        if (instancePart.isNotEmpty()) {
            instancePart.split('~').forEachIndexed { index, part ->
                if (index == 0) {
                    instanceName = part
                    return@forEachIndexed
                }
                val open = part.indexOf('(')
                val close = if (open >= 0) part.lastIndexOf(')') else -1
                val key = if (close >= 0) part.substring(0, open) else part
                val value = if (open >= 0 && close > open) part.substring(open + 1, close) else ""
                when (key) {
                    "hidden" -> hiddenId = value
                    "private" -> privateId = value
                    "friends" -> friendsId = value
                    "canRequestInvite" -> canRequestInvite = true
                    "region" -> region = value
                    "group" -> groupId = value
                    "groupAccessType" -> groupAccessType = value
                }
            }
        }

        var accessType = "public"
        if (privateId != null) {
            accessType = if (canRequestInvite) "invite+" else "invite"
        } else if (friendsId != null) {
            accessType = "friends"
        } else if (hiddenId != null) {
            accessType = "friends+"
        } else if (groupId != null) {
            accessType = "group"
            if (groupAccessType == "public") accessType = "groupPublic"
            if (groupAccessType == "plus") accessType = "groupPlus"
        }

        val effectiveRegion = when {
            region.isNotBlank() -> region
            instancePart.isNotEmpty() -> "us"
            else -> ""
        }
        return Info(
            raw = location,
            worldId = worldId,
            instanceId = instancePart,
            accessType = accessType,
            accessLabel = accessLabel(accessType),
            region = effectiveRegion,
            isRealInstance = worldId.isNotBlank(),
        )
    }

    private fun accessLabel(accessType: String): String = when (accessType) {
        "public" -> "公开"
        "friends" -> "仅好友"
        "friends+" -> "好友+"
        "invite" -> "仅邀请"
        "invite+" -> "邀请+"
        "group" -> "群组"
        "groupPublic" -> "群组公开"
        "groupPlus" -> "群组+"
        else -> accessType
    }
}
