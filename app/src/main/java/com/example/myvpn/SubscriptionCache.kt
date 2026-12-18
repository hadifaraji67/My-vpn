package com.example.myvpn

import android.content.Context

object SubscriptionCache {
    private const val PREFS = "myvpn_sub_cache"
    private const val KEY_LINKS = "cached_links"
    private const val KEY_URL = "last_url"
    private const val KEY_TIME = "last_fetch_time"
    private const val FRESH_MS = 6 * 60 * 60 * 1000L // ۶ ساعت

    fun save(context: Context, url: String, links: List<String>) {
        if (links.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_LINKS, links.joinToString("\n"))
            .putString(KEY_URL, url)
            .putLong(KEY_TIME, System.currentTimeMillis())
            .apply()
    }

    fun load(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val joined = prefs.getString(KEY_LINKS, "") ?: ""
        if (joined.isBlank()) return emptyList()
        return joined.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun loadForUrl(context: Context, url: String): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastUrl = prefs.getString(KEY_URL, "") ?: ""
        if (lastUrl != url) return emptyList()
        return load(context)
    }

    fun getLastFetchTime(context: Context): Long {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_TIME, 0L)
    }

    fun isFresh(context: Context): Boolean {
        val t = getLastFetchTime(context)
        return t > 0 && (System.currentTimeMillis() - t) < FRESH_MS
    }

    fun getLastUrl(context: Context): String {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_URL, "") ?: ""
    }

    fun ageLabel(context: Context): String {
        val t = getLastFetchTime(context)
        if (t == 0L) return "هنوز ذخیره نشده"
        val diff = System.currentTimeMillis() - t
        val mins = diff / 60000
        return when {
            mins < 1 -> "همین حالا"
            mins < 60 -> "$mins دقیقه پیش"
            else -> "${mins / 60} ساعت پیش"
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
