package com.example.myvpn

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ListView
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.util.Locale

class SplitTunnelActivity : AppCompatActivity() {

    private class AppItem(val label: String, val pkg: String)

    private val allApps = ArrayList<AppItem>()
    private val shownApps = ArrayList<AppItem>()
    private val selected = HashSet<String>()
    private lateinit var prefs: SharedPreferences
    private lateinit var adapter: AppAdapter
    private lateinit var hintText: TextView
    private lateinit var countText: TextView
    private lateinit var listView: ListView
    private var query = ""
    private lateinit var applyButton: Button
    private lateinit var vpnStateText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_split_tunnel)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        selected.addAll(prefs.getStringSet(KEY_APPS, emptySet()) ?: emptySet())

        findViewById<ImageButton>(R.id.splitBackButton).setOnClickListener { finish() }
        hintText = findViewById(R.id.splitHintText)
        countText = findViewById(R.id.splitCountText)
        listView = findViewById(R.id.splitList)
        adapter = AppAdapter()
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            if (position in 0 until shownApps.size) toggle(shownApps[position].pkg)
        }

        val group = findViewById<RadioGroup>(R.id.splitModeGroup)
        when (prefs.getInt(KEY_MODE, 0)) {
            1 -> group.check(R.id.splitModeBypass)
            2 -> group.check(R.id.splitModeOnly)
            else -> group.check(R.id.splitModeOff)
        }
        group.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.splitModeBypass) 1
            else if (checkedId == R.id.splitModeOnly) 2
            else 0
            prefs.edit().putInt(KEY_MODE, mode).apply()
            updateTexts()
        }

        findViewById<EditText>(R.id.splitSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                applyFilter()
            }
        })

        applyButton = findViewById(R.id.splitApplyButton)
        vpnStateText = findViewById(R.id.splitVpnStateText)
        applyButton.setOnClickListener { restartVpn() }
        findViewById<Button>(R.id.splitClearButton).setOnClickListener {
            selected.clear()
            prefs.edit().putStringSet(KEY_APPS, HashSet(selected)).apply()
            adapter.notifyDataSetChanged()
            updateTexts()
        }

        updateTexts()
        refreshVpnState()
        loadApps()
    }

    override fun onResume() {
        super.onResume()
        refreshVpnState()
    }

    // تغییرات فقط هنگام ساخت تونل اعمال می‌شود؛ اگر VPN روشن است باید دوباره وصل شود
    private fun refreshVpnState() {
        if (VpnState.connected) {
            applyButton.visibility = View.VISIBLE
            vpnStateText.text = "VPN الان روشن است؛ تغییرات تا اتصال مجدد اعمال نمی‌شوند."
        } else {
            applyButton.visibility = View.GONE
            vpnStateText.text = ""
        }
    }

    private fun restartVpn() {
        vpnStateText.text = "در حال اتصال مجدد با تنظیمات جدید..."
        applyButton.isEnabled = false
        startService(Intent(this, MyVpnService::class.java).apply { action = MyVpnService.ACTION_STOP })
        Handler(Looper.getMainLooper()).postDelayed({
            ContextCompat.startForegroundService(
                this,
                Intent(this, MyVpnService::class.java).apply { action = MyVpnService.ACTION_START }
            )
            applyButton.isEnabled = true
            vpnStateText.text = "اتصال مجدد شروع شد؛ چند ثانیه صبر کنید."
        }, 2000)
    }

    private fun loadApps() {
        Thread {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val list = pm.queryIntentActivities(intent, 0)
            val seen = HashSet<String>()
            val items = ArrayList<AppItem>()
            for (ri in list) {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName || !seen.add(pkg)) continue
                val label = try {
                    ri.loadLabel(pm).toString()
                } catch (_: Throwable) {
                    pkg
                }
                items.add(AppItem(label, pkg))
            }
            items.sortBy { it.label.lowercase(Locale.ROOT) }
            runOnUiThread {
                allApps.clear()
                allApps.addAll(items)
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        shownApps.clear()
        val matched = ArrayList<AppItem>()
        for (a in allApps) {
            if (query.isEmpty() ||
                a.label.lowercase(Locale.ROOT).contains(query) ||
                a.pkg.lowercase(Locale.ROOT).contains(query)
            ) {
                matched.add(a)
            }
        }
        // برنامه‌های انتخاب‌شده بالا می‌آیند (فقط هنگام بارگذاری/جستجو، نه هنگام تیک زدن)
        matched.sortWith(compareByDescending<AppItem> { selected.contains(it.pkg) }
            .thenBy { it.label.lowercase(Locale.ROOT) })
        shownApps.addAll(matched)
        adapter.notifyDataSetChanged()
    }

    private fun toggle(pkg: String) {
        if (!selected.remove(pkg)) selected.add(pkg)
        prefs.edit().putStringSet(KEY_APPS, HashSet(selected)).apply()
        adapter.notifyDataSetChanged()
        updateTexts()
    }

    private fun updateTexts() {
        val mode = prefs.getInt(KEY_MODE, 0)
        var hint = when (mode) {
            1 -> "برنامه‌های تیک‌خورده از VPN رد نمی‌شوند و مستقیم به اینترنت می‌روند."
            2 -> "فقط برنامه‌های تیک‌خورده از VPN استفاده می‌کنند؛ بقیه مستقیم می‌روند."
            else -> "همه برنامه‌ها از VPN استفاده می‌کنند."
        }
        if (mode == 2 && selected.isEmpty()) {
            hint += "\nهیچ برنامه‌ای انتخاب نشده؛ فعلاً مثل حالت خاموش عمل می‌کند."
        }
        hintText.text = hint
        countText.text = "انتخاب‌شده: ${selected.size} • تغییرات بعد از اتصال مجدد VPN اعمال می‌شود"
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount(): Int = shownApps.size
        override fun getItem(position: Int): Any = shownApps[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: LayoutInflater.from(this@SplitTunnelActivity)
                .inflate(R.layout.item_split_app, parent, false)
            val item = shownApps[position]
            v.findViewById<TextView>(R.id.appLabel).text = item.label
            v.findViewById<TextView>(R.id.appPackage).text = item.pkg
            v.findViewById<CheckBox>(R.id.appCheck).isChecked = selected.contains(item.pkg)
            val icon = v.findViewById<ImageView>(R.id.appIcon)
            try {
                icon.setImageDrawable(packageManager.getApplicationIcon(item.pkg))
            } catch (_: Throwable) {
                icon.setImageDrawable(null)
            }
            return v
        }
    }

    companion object {
        const val PREFS = "split_prefs"
        const val KEY_MODE = "mode"
        const val KEY_APPS = "apps"
    }
}
