package com.example.myvpn

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.UUID

/** مدیریت چند اشتراک/لینک: هر مورد نام، مقدار و وضعیت فعال/غیرفعال دارد. */
object SubscriptionStore {

    data class Sub(val id: String, val name: String, val value: String, val enabled: Boolean) {
        val isUrl: Boolean get() = value.startsWith("http://") || value.startsWith("https://")
    }

    private const val PREFS = "myvpn_subs"
    private const val KEY = "subs"
    private const val KEY_MIGRATED = "migrated"
    private const val UI_PREFS = "myvpn_ui_prefs"

    fun load(context: Context): List<Sub> {
        migrateIfNeeded(context)
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        val out = ArrayList<Sub>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val value = o.optString("value").trim()
                if (value.isEmpty()) continue
                out.add(Sub(o.optString("id", UUID.randomUUID().toString()), o.optString("name"), value, o.optBoolean("enabled", true)))
            }
        } catch (_: Throwable) {}
        return out
    }

    private fun save(context: Context, list: List<Sub>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(JSONObject().put("id", s.id).put("name", s.name).put("value", s.value).put("enabled", s.enabled))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
        // سازگاری با بقیه برنامه: متن ترکیبی اشتراک‌های فعال در saved_link نگه داشته می‌شود
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).edit()
            .putString("saved_link", combine(list)).apply()
    }

    private fun combine(list: List<Sub>): String =
        list.filter { it.enabled }.joinToString("\n") { it.value }

    fun combinedRaw(context: Context): String = combine(load(context))

    private fun migrateIfNeeded(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_MIGRATED, false)) return
        prefs.edit().putBoolean(KEY_MIGRATED, true).apply()
        val legacy = context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .getString("saved_link", "")?.trim() ?: ""
        if (legacy.isEmpty() || (prefs.getString(KEY, "[]") ?: "[]") != "[]") return
        val list = ArrayList<Sub>()
        for (line in legacy.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            list.add(Sub(UUID.randomUUID().toString(), autoName(line, list.size + 1), line, true))
        }
        val arr = JSONArray()
        for (s in list) arr.put(JSONObject().put("id", s.id).put("name", s.name).put("value", s.value).put("enabled", true))
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    private fun autoName(value: String, index: Int): String {
        try {
            if (value.startsWith("http://") || value.startsWith("https://")) {
                val host = URI(value).host
                if (!host.isNullOrEmpty()) return host
            } else if (value.contains("#")) {
                val frag = URLDecoder.decode(value.substringAfterLast("#"), "UTF-8").trim()
                if (frag.isNotEmpty()) return frag.take(40)
            }
        } catch (_: Throwable) {}
        return "لینک $index"
    }

    // هر خط یک اشتراک/لینک جدا اضافه می‌شود؛ نام فقط برای مورد تکی استفاده می‌شود
    fun add(context: Context, name: String, text: String): List<Sub> {
        val list = load(context).toMutableList()
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val added = ArrayList<Sub>()
        for (line in lines) {
            if (list.any { it.value == line }) continue
            val n = if (lines.size == 1 && name.isNotBlank()) name.trim() else autoName(line, list.size + 1)
            val s = Sub(UUID.randomUUID().toString(), n, line, true)
            list.add(s)
            added.add(s)
        }
        save(context, list)
        return added
    }

    fun remove(context: Context, id: String) {
        save(context, load(context).filter { it.id != id })
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean) {
        save(context, load(context).map { if (it.id == id) it.copy(enabled = enabled) else it })
    }

    fun nodeCount(context: Context, sub: Sub): Int =
        if (sub.isUrl) SubscriptionCache.loadByUrl(context, sub.value).size else 1

    fun ageLabel(context: Context, sub: Sub): String {
        if (!sub.isUrl) return "لینک مستقیم"
        val t = SubscriptionCache.lastFetchTimeForUrl(context, sub.value)
        if (t <= 0L) return "هنوز بروزرسانی نشده"
        val min = (System.currentTimeMillis() - t) / 60000
        return when {
            min < 1 -> "همین الان"
            min < 60 -> "$min دقیقه پیش"
            min < 60 * 24 -> "${min / 60} ساعت پیش"
            else -> "${min / (60 * 24)} روز پیش"
        }
    }
}
