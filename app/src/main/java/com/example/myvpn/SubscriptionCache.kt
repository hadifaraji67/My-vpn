package com.example.myvpn

import android.content.Context

object SubscriptionCache {
    private const val PREFS = "myvpn_sub_cache"
    private const val KEY_LINKS = "cached_links"
    private const val KEY_URL = "last_url"
    private const val KEY_TIME = "last_fetch_time"
    private const val FRESH_MS = 6 * 60 * 60 * 1000L

    fun save(context: Context, url: String, links: List<String>) {
        if (links.isEmpty()) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LINKS, links.joinToString("\n"))
            .putString(KEY_URL, url)
            .putLong(KEY_TIME, System.currentTimeMillis())
            .apply()
    }

    fun load(context: Context): List<String> {
        val joined = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LINKS, "") ?: ""
        if (joined.isBlank()) return emptyList()
        return joined.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun loadForUrl(context: Context, url: String): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastUrl = prefs.getString(KEY_URL, "") ?: ""
        if (lastUrl != url) return emptyList()
        return load(context)
    }

    fun getLastFetchTime(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_TIME, 0L)

    fun isFresh(context: Context): Boolean {
        val t = getLastFetchTime(context)
        return t > 0 && (System.currentTimeMillis() - t) < FRESH_MS
    }

    fun ageLabel(context: Context): String {
        val t = getLastFetchTime(context)
        if (t == 0L) return "هنوز ذخیره نشده"
        val mins = (System.currentTimeMillis() - t) / 60000
        return when {
            mins < 1 -> "همین حالا"
            mins < 60 -> "$mins دقیقه پیش"
            else -> "${mins / 60} ساعت پیش"
        }
    }
}
