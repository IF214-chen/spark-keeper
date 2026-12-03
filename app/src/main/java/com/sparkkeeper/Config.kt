package com.sparkkeeper

import android.content.Context

data class Cfg(
    val friends: List<String>,
    val texts: List<String>,
    /** 支持多个时间点，如 ["09:30", "20:00"] */
    val times: List<String>,
    /** "popup" 弹窗提醒 / "auto" 静默全自动 */
    val mode: String = "popup"
) {
    fun timePairs(): List<Pair<Int, Int>> = times.mapNotNull { parse(it) }

    companion object {
        fun parse(s: String): Pair<Int, Int>? {
            val p = s.trim().split(":")
            if (p.size != 2) return null
            val h = p[0].trim().toIntOrNull() ?: return null
            val m = p[1].trim().toIntOrNull() ?: return null
            if (h !in 0..23 || m !in 0..59) return null
            return h to m
        }
    }
}

object Config {
    private const val SP = "spark"
    private const val DEFAULT_TEXTS = "早\n在吗\n打卡\n今天也要加油\n冒个泡\n签到\n晚安\n吃饭了吗"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE)

    fun load(ctx: Context): Cfg {
        val p = sp(ctx)

        val friends = (p.getString("friends", "") ?: "")
            .split("\n").map { it.trim() }.filter { it.isNotEmpty() }

        val texts = (p.getString("texts", DEFAULT_TEXTS) ?: DEFAULT_TEXTS)
            .split("\n").map { it.trim() }.filter { it.isNotEmpty() }

        val rawTimes = p.getString("times", "09:30") ?: "09:30"
        val times = rawTimes
            .split(",", "，", "\n")
            .map { it.trim() }
            .filter { Cfg.parse(it) != null }
            .ifEmpty { listOf("09:30") }

        val mode = p.getString("mode", "popup") ?: "popup"
        return Cfg(friends, texts, times, mode)
    }

    fun save(ctx: Context, friends: String, texts: String, times: String, mode: String = "popup") {
        sp(ctx).edit()
            .putString("friends", friends)
            .putString("texts", texts)
            .putString("times", times)
            .putString("mode", mode)
            .apply()
    }

    fun markDone(ctx: Context, sent: Int) {
        val now = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
            .format(java.util.Date())
        sp(ctx).edit().putString("last_run", now).putInt("last_sent", sent).apply()
    }

    fun statusText(ctx: Context): String {
        val p = sp(ctx)
        val last = p.getString("last_run", "从未") ?: "从未"
        val n = p.getInt("last_sent", 0)
        return "上次执行：$last（成功 $n 人）"
    }
}
