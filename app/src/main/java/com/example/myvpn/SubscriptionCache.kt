package com.example.myvpn

import android.content.Context

object SubscriptionCache {
    private const val PREFS = "myvpn_sub_cache"
    private const val KEY_LINKS = "cached_links"
    private const val KEY_URL = "last_url"
    private const val KEY_TIME = "last_fetch_time"
    private const val FRESH_MS = 6 * 60 * 60 * 1000L

    private fun urlKey(url: String): String = Integer.toHexString(url.hashCode())

    fun save(context: Context, url: String, links: List<String>) {
        if (links.isEmpty()) return
        val now = System.currentTimeMillis()
        val joined = links.joinToString("\n")
        val k = urlKey(url)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LINKS, joined)
            .putString(KEY_URL, url)
            .putLong(KEY_TIME, now)
            .putString("links_$k", joined)
            .putLong("time_$k", now)
            .apply()
    }

    // کش مخصوص یک آدرس اشتراک (برای چند اشتراک هم‌زمان)
    fun loadByUrl(context: Context, url: String): List<String> {
        val joined = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("links_${urlKey(url)}", "") ?: ""
        if (joined.isBlank()) return emptyList()
        return joined.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun isFreshUrl(context: Context, url: String): Boolean {
        val t = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("time_${urlKey(url)}", 0L)
        return t > 0 && (System.currentTimeMillis() - t) < FRESH_MS
    }

    fun load(context: Context): List<String> {
        val joined = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LINKS, "") ?: ""
        if (joined.isBlank()) return emptyList()
        return joined.lines().map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun loadForUrl(context: Context, url: String): List<String> {
        val perUrl = loadByUrl(context, url)
        if (perUrl.isNotEmpty()) return perUrl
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

    fun lastFetchTimeForUrl(context: Context, url: String): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("time_${urlKey(url)}", 0L)
}
