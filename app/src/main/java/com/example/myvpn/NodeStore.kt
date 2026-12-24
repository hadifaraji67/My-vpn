package com.example.myvpn

import android.content.Context
import org.json.JSONObject

object NodeStore {
    private const val PREFS = "myvpn_nodes"
    private const val KEY_FAV = "favorites"
    private const val KEY_PINGS = "last_pings"
    private const val MAX_PINGS = 300
    private const val KEY_LAST_GOOD = "last_good_node"
    private const val KEY_FAILS = "smart_fails"
    private const val FAIL_TTL_MS = 30L * 60L * 1000L

    fun key(address: String, port: Int): String = "$address:$port"

    fun favorites(context: Context): Set<String> {
        val set = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_FAV, emptySet()) ?: emptySet()
        return HashSet(set)
    }

    fun isFavorite(context: Context, key: String): Boolean = favorites(context).contains(key)

    // خروجی: وضعیت جدید (true = علاقه‌مندی شد)
    fun toggleFavorite(context: Context, key: String): Boolean {
        val set = favorites(context).toMutableSet()
        val nowFav: Boolean
        if (set.contains(key)) {
            set.remove(key)
            nowFav = false
        } else {
            set.add(key)
            nowFav = true
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_FAV, HashSet(set))
            .apply()
        return nowFav
    }

    fun savePings(context: Context, results: List<NodePinger.Result>) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = try {
            JSONObject(prefs.getString(KEY_PINGS, "{}") ?: "{}")
        } catch (_: Throwable) {
            JSONObject()
        }
        val now = System.currentTimeMillis()
        val currentKeys = HashSet<String>()
        for (r in results) {
            val k = key(r.address, r.port)
            currentKeys.add(k)
            val ms = r.pingMs
            if (r.success && ms != null) {
                obj.put(k, JSONObject().put("ms", ms).put("t", now))
            }
        }
        if (obj.length() > MAX_PINGS) {
            val keys = ArrayList<String>()
            val it = obj.keys()
            while (it.hasNext()) keys.add(it.next())
            for (k in keys) {
                if (obj.length() <= MAX_PINGS) break
                if (!currentKeys.contains(k)) obj.remove(k)
            }
        }
        prefs.edit().putString(KEY_PINGS, obj.toString()).apply()
    }

    // آخرین پینگ موفق این کانفیگ (میلی‌ثانیه) یا null
    fun lastGoodPing(context: Context, key: String): Long? {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PINGS, null) ?: return null
        return try {
            val o = JSONObject(raw).optJSONObject(key) ?: return null
            o.optLong("ms", -1L).takeIf { it >= 0 }
        } catch (_: Throwable) {
            null
        }
    }

    // آخرین کانفیگی که اتصال هوشمند برایش اینترنت واقعی تأیید کرد
    fun setLastGoodNode(context: Context, key: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_GOOD, key).apply()
    }

    fun lastGoodNode(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_GOOD, null)

    // همه آخرین پینگ‌های موفق ذخیره‌شده: کلید کانفیگ -> میلی‌ثانیه
    fun allPings(context: Context): Map<String, Long> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PINGS, null) ?: return emptyMap()
        val out = HashMap<String, Long>()
        try {
            val obj = JSONObject(raw)
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val ms = obj.optJSONObject(k)?.optLong("ms", -1L) ?: -1L
                if (ms >= 0) out[k] = ms
            }
        } catch (_: Throwable) {}
        return out
    }

    // ---------- حافظه نتیجه اتصال هوشمند ----------
    // کانفیگی که در تست واقعی شکست خورد تا ۳۰ دقیقه آخر تست می‌شود، تا تلاش بعدی کانفیگ‌های تازه را امتحان کند
    fun markSmartResult(context: Context, key: String, ok: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val obj = try {
            JSONObject(prefs.getString(KEY_FAILS, "{}") ?: "{}")
        } catch (_: Throwable) {
            JSONObject()
        }
        val now = System.currentTimeMillis()
        val expired = ArrayList<String>()
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (now - obj.optLong(k, 0L) > FAIL_TTL_MS) expired.add(k)
        }
        for (k in expired) obj.remove(k)
        if (ok) obj.remove(key) else obj.put(key, now)
        prefs.edit().putString(KEY_FAILS, obj.toString()).apply()
    }

    fun recentlyFailed(context: Context): Set<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FAILS, null) ?: return emptySet()
        val out = HashSet<String>()
        try {
            val obj = JSONObject(raw)
            val now = System.currentTimeMillis()
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (now - obj.optLong(k, 0L) <= FAIL_TTL_MS) out.add(k)
            }
        } catch (_: Throwable) {}
        return out
    }

    // آمار موفقیت هر «نوع» کانفیگ (مثلاً reality|tcp یا tls|grpc) برای اولویت‌دهی در تلاش‌های بعدی
    fun recordProfile(context: Context, tag: String, ok: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val name = if (ok) "pok_$tag" else "pfail_$tag"
        prefs.edit().putInt(name, prefs.getInt(name, 0) + 1).apply()
    }

    fun profileScore(context: Context, tag: String): Double {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ok = prefs.getInt("pok_$tag", 0)
        val fail = prefs.getInt("pfail_$tag", 0)
        return (ok + 1.0) / (ok + fail + 2.0)
    }
}
