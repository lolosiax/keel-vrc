package moe.lolosia.vrcls.time

import kotlin.time.Clock

/**
 * 日期工具：把时间戳换算成 UTC 自然日 `YYYY-MM-DD`（`/v2/api/account/usage` 的日期口径）。
 *
 * 仅做固定天数偏移（最近 7/30 天）与格式校验，不引入日期库。
 */
internal object VrclsDates {

    private const val MILLIS_PER_DAY = 86_400_000L

    /** 当前 UTC 自然日。 */
    fun today(): String = formatDays(nowDays())

    /** [daysAgo] 天前的 UTC 自然日（0 即今天）。 */
    fun daysAgo(daysAgo: Int): String = formatDays(nowDays() - daysAgo)

    /** 校验 `YYYY-MM-DD` 并返回合法日期；非法返回 null（只校验格式与范围）。 */
    fun normalize(value: String): String? {
        val text = value.trim()
        if (text.length != 10 || text[4] != '-' || text[7] != '-') return null
        val year = text.substring(0, 4).toIntOrNull() ?: return null
        val month = text.substring(5, 7).toIntOrNull() ?: return null
        val day = text.substring(8, 10).toIntOrNull() ?: return null
        if (year !in 2000..2100 || month !in 1..12 || day !in 1..31) return null
        if (day > daysInMonth(year, month)) return null
        return text
    }

    private fun nowDays(): Long = Clock.System.now().toEpochMilliseconds() / MILLIS_PER_DAY

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        else -> if (isLeap(year)) 29 else 28
    }

    private fun isLeap(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

    /** 自 1970-01-01 起的天数换算为公历日期（Howard Hinnant civil_from_days）。 */
    private fun formatDays(days: Long): String {
        val z = days + 719_468L
        val era = (if (z >= 0) z else z - 146_096L) / 146_097L
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1_460L + doe / 36_524L - doe / 146_096L) / 365L
        var year = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val day = doy - (153L * mp + 2L) / 5L + 1L
        val month = mp + (if (mp < 10L) 3L else -9L)
        if (month <= 2L) year += 1L
        return "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
    }
}
