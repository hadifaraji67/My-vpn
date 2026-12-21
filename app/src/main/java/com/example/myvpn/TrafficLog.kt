package com.example.myvpn

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** مجموع حجم دانلود/آپلود (امروز و کل) که از شمارنده ترافیک برنامه جمع می‌شود. */
object TrafficLog {
    private const val PREFS = "myvpn_traffic"

    private fun dayKey(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    @Synchronized
    fun add(context: Context, rx: Long, tx: Long) {
        if (rx <= 0L && tx <= 0L) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = dayKey()
        val sameDay = p.getString("day", "") == day
        val dayRx = if (sameDay) p.getLong("day_rx", 0L) else 0L
        val dayTx = if (sameDay) p.getLong("day_tx", 0L) else 0L
        p.edit()
            .putString("day", day)
            .putLong("day_rx", dayRx + rx.coerceAtLeast(0L))
            .putLong("day_tx", dayTx + tx.coerceAtLeast(0L))
            .putLong("total_rx", p.getLong("total_rx", 0L) + rx.coerceAtLeast(0L))
            .putLong("total_tx", p.getLong("total_tx", 0L) + tx.coerceAtLeast(0L))
            .apply()
    }

    fun today(context: Context): Pair<Long, Long> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getString("day", "") != dayKey()) return Pair(0L, 0L)
        return Pair(p.getLong("day_rx", 0L), p.getLong("day_tx", 0L))
    }

    fun total(context: Context): Pair<Long, Long> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Pair(p.getLong("total_rx", 0L), p.getLong("total_tx", 0L))
    }

    fun format(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        return when {
            b < 1024.0 -> String.format(Locale.US, "%d B", b.toLong())
            b < 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            b < 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
