package com.example.myvpn

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** پشتیبان‌گیری و بازیابی تنظیمات (لینک اشتراک، علاقه‌مندی‌ها، Split Tunneling) به‌صورت JSON. */
object BackupManager {

    // فقط این فایل‌های تنظیمات پشتیبان‌گیری می‌شوند
    private val PREF_FILES = listOf("myvpn_ui_prefs", "myvpn_nodes", "split_prefs")
    // کش پینگ‌ها حجیم و موقتی است
    private val SKIP_KEYS = setOf("last_pings")

    fun export(context: Context): String {
        val root = JSONObject()
        root.put("app", "MyVPN")
        root.put("version", 1)
        val prefsObj = JSONObject()
        for (name in PREF_FILES) {
            val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val fileObj = JSONObject()
            for ((k, v) in sp.all) {
                if (k in SKIP_KEYS || v == null) continue
                val item = JSONObject()
                when (v) {
                    is String -> item.put("t", "s").put("v", v)
                    is Boolean -> item.put("t", "b").put("v", v)
                    is Int -> item.put("t", "i").put("v", v)
                    is Long -> item.put("t", "l").put("v", v)
                    is Float -> item.put("t", "f").put("v", v.toDouble())
                    is Set<*> -> {
                        val arr = JSONArray()
                        for (e in v) if (e is String) arr.put(e)
                        item.put("t", "ss").put("v", arr)
                    }
                    else -> continue
                }
                fileObj.put(k, item)
            }
            prefsObj.put(name, fileObj)
        }
        root.put("prefs", prefsObj)
        return root.toString(2)
    }

    // خروجی: تعداد مقدارهای بازیابی‌شده؛ در صورت JSON نامعتبر استثنا می‌دهد
    fun import(context: Context, json: String): Int {
        val root = JSONObject(json.trim())
        require(root.optString("app") == "MyVPN") { "این فایل پشتیبان MyVPN نیست" }
        val prefsObj = root.optJSONObject("prefs") ?: throw IllegalArgumentException("پشتیبان خالی است")
        var count = 0
        for (name in PREF_FILES) {
            val fileObj = prefsObj.optJSONObject(name) ?: continue
            val ed = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            val keys = fileObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k in SKIP_KEYS) continue
                val item = fileObj.optJSONObject(k) ?: continue
                when (item.optString("t")) {
                    "s" -> ed.putString(k, item.optString("v"))
                    "b" -> ed.putBoolean(k, item.optBoolean("v"))
                    "i" -> ed.putInt(k, item.optInt("v"))
                    "l" -> ed.putLong(k, item.optLong("v"))
                    "f" -> ed.putFloat(k, item.optDouble("v").toFloat())
                    "ss" -> {
                        val arr = item.optJSONArray("v") ?: continue
                        val set = HashSet<String>()
                        for (i in 0 until arr.length()) set.add(arr.optString(i))
                        ed.putStringSet(k, set)
                    }
                    else -> continue
                }
                count++
            }
            ed.apply()
        }
        return count
    }
}
