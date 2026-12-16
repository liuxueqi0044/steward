package dev.steward

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate

/** Shared by all model calls, including calls still in flight during a settings reload. */
class DailyBudget internal constructor(
    context: Context,
    private val options: Options,
    private val today: () -> LocalDate
) {
    constructor(context: Context, options: Options) : this(context, options, { LocalDate.now() })

    private companion object {
        val lock = Any()
    }

    private val prefs = context.getSharedPreferences("steward.daily_budget", Context.MODE_PRIVATE)

    // Commit the reservation before sending. A timeout, cancellation or process death must not refund it.
    fun beforeCall(): String = synchronized(lock) {
        val day = today()
        val date = day.toString()
        val calls = prefs.getInt("$date.calls", 0)
        if (calls >= options.dailyCallLimit)
            throw Park("DAILY_BUDGET", "$date 已达到每日 API 调用上限（$calls 次）")
        val tokens = prefs.getLong("$date.tokens", 0L)
        if (options.dailyTokenBudget != null && tokens >= options.dailyTokenBudget)
            throw Park("DAILY_BUDGET", "$date 已达到每日 Token 上限（已用 $tokens）")

        val edit = prefs.edit().putInt("$date.calls", calls + 1)
        if (calls == 0) {
            // Keep yesterday's bucket for responses crossing midnight. No timer or background sweep.
            val yesterday = day.minusDays(1).toString()
            prefs.all.keys.filter { it < yesterday }.forEach { edit.remove(it) }
        }
        persist(edit)
        date
    }

    fun record(date: String, totalTokens: Long) {
        if (totalTokens <= 0L) return
        synchronized(lock) {
            if (!prefs.contains("$date.calls")) return
            val used = prefs.getLong("$date.tokens", 0L)
            val next = used + totalTokens.coerceAtMost(Long.MAX_VALUE - used)
            persist(prefs.edit().putLong("$date.tokens", next))
        }
    }

    private fun persist(edit: SharedPreferences.Editor) {
        if (!edit.commit()) throw Park("DAILY_BUDGET", "每日 API 用量保存失败，请检查手机存储空间")
    }
}
