package com.example.myvpn

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButtonToggleGroup
import java.util.Locale

/**
 * «کانفیگ‌ها و اشتراک‌ها»: اشتراک‌ها (چندتایی)، لیست کانفیگ‌ها (⭐، پینگ، جستجو) و تست اتصال در یک صفحه با سه تب.
 * اتصال به کانفیگ یا اتصال هوشمند با نتیجه‌ی Activity به صفحه اصلی برمی‌گردد.
 */
class HubActivity : AppCompatActivity() {

    private class NodeItem(
        val index: Int,
        val protocol: String,
        val address: String,
        val port: Int,
        val tags: String
    ) {
        val key: String get() = NodeStore.key(address, port)
    }

    private lateinit var paneSubs: View
    private lateinit var paneNodes: View
    private lateinit var paneTest: View

    // اشتراک‌ها
    private val subs = ArrayList<SubscriptionStore.Sub>()
    private lateinit var subsAdapter: SubAdapter
    private lateinit var subsStatus: TextView

    // کانفیگ‌ها
    private val allNodes = ArrayList<NodeItem>()
    private val shownNodes = ArrayList<NodeItem>()
    private var sortedLinks: List<String> = emptyList()
    private var pings: Map<String, Long> = emptyMap()
    private var onlyFav = false
    private var query = ""
    private var nodesDirty = true
    private lateinit var nodesAdapter: NodeAdapter
    private lateinit var nodesStatus: TextView
    private lateinit var nodesPingButton: Button

    // تست
    private lateinit var testPingResult: TextView
    private lateinit var testIpResult: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_hub)
        findViewById<ImageButton>(R.id.hubBackButton).setOnClickListener { finish() }
        paneSubs = findViewById(R.id.paneSubs)
        paneNodes = findViewById(R.id.paneNodes)
        paneTest = findViewById(R.id.paneTest)

        initSubs()
        initNodes()
        initTest()

        val tabs = findViewById<MaterialButtonToggleGroup>(R.id.hubTabs)
        tabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) showTab(checkedId)
        }
        val requested = intent.getIntExtra(EXTRA_TAB, -1)
        val first = when {
            requested == 0 -> R.id.tabSubs
            requested == 1 -> R.id.tabNodes
            requested == 2 -> R.id.tabTest
            subs.isNotEmpty() -> R.id.tabNodes
            else -> R.id.tabSubs
        }
        tabs.check(first)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun showTab(id: Int) {
        paneSubs.visibility = if (id == R.id.tabSubs) View.VISIBLE else View.GONE
        paneNodes.visibility = if (id == R.id.tabNodes) View.VISIBLE else View.GONE
        paneTest.visibility = if (id == R.id.tabTest) View.VISIBLE else View.GONE
        if (id == R.id.tabNodes && nodesDirty) loadNodes()
        if (id == R.id.tabSubs) reloadSubs()
    }

    // ======================= اشتراک‌ها =======================
    private fun initSubs() {
        subsStatus = findViewById(R.id.subsStatusText)
        val list = findViewById<ListView>(R.id.subsList)
        subsAdapter = SubAdapter()
        list.adapter = subsAdapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (position in 0 until subs.size) refreshSubs(subs[position])
        }
        findViewById<Button>(R.id.subsAddButton).setOnClickListener { showAddDialog() }
        findViewById<Button>(R.id.subsRefreshButton).setOnClickListener { refreshSubs(null) }
        reloadSubs()
    }

    private fun reloadSubs() {
        subs.clear()
        subs.addAll(SubscriptionStore.load(this))
        subsAdapter.notifyDataSetChanged()
        val active = subs.count { it.enabled }
        subsStatus.text = if (subs.isEmpty()) {
            "هنوز اشتراکی اضافه نشده. «افزودن اشتراک» را بزنید."
        } else {
            "${subs.size} مورد • $active فعال • کانفیگ‌های موارد فعال ادغام می‌شوند • برای بروزرسانی یک مورد، روی آن بزنید"
        }
    }

    private fun refreshSubs(target: SubscriptionStore.Sub?) {
        val urls = (if (target != null) listOf(target) else subs.filter { it.enabled }).filter { it.isUrl }
        if (urls.isEmpty()) {
            subsStatus.text = "اشتراک آنلاینی برای بروزرسانی نیست."
            return
        }
        subsStatus.text = "در حال بروزرسانی..."
        Thread {
            var ok = 0
            var fail = 0
            var nodes = 0
            for (s in urls) {
                try {
                    val links = ConfigBuilder.extractAllLinks(s.value)
                    if (links.isNotEmpty()) {
                        SubscriptionCache.save(this, s.value, links)
                        ok++
                        nodes += links.size
                    } else {
                        fail++
                    }
                } catch (_: Throwable) {
                    fail++
                }
            }
            runOnUiThread {
                nodesDirty = true
                reloadSubs()
                subsStatus.text = "بروزرسانی شد: $ok موفق" +
                    (if (fail > 0) "، $fail ناموفق" else "") + " • $nodes کانفیگ"
            }
        }.start()
    }

    private fun showAddDialog() {
        val pad = dp(20)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }
        val nameEt = EditText(this).apply {
            hint = "نام (اختیاری)"
            setSingleLine(true)
        }
        val valueEt = EditText(this).apply {
            hint = "لینک اشتراک یا vless:// ... (هر خط یک مورد)"
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val paste = Button(this).apply {
            text = "چسباندن از کلیپ‌بورد"
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this@HubActivity)?.toString() ?: ""
                if (t.isNotBlank()) valueEt.setText(t)
            }
        }
        box.addView(nameEt)
        box.addView(valueEt)
        box.addView(paste)
        AlertDialog.Builder(this)
            .setTitle("افزودن اشتراک")
            .setView(box)
            .setPositiveButton("افزودن") { _, _ ->
                val added = SubscriptionStore.add(this, nameEt.text.toString(), valueEt.text.toString())
                nodesDirty = true
                reloadSubs()
                if (added.isEmpty()) {
                    Toast.makeText(this, "چیزی اضافه نشد (خالی یا تکراری)", Toast.LENGTH_SHORT).show()
                } else {
                    refreshSubs(null)
                }
            }
            .setNegativeButton("لغو", null)
            .show()
    }

    private inner class SubAdapter : BaseAdapter() {
        override fun getCount(): Int = subs.size
        override fun getItem(position: Int): Any = subs[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: LayoutInflater.from(this@HubActivity).inflate(R.layout.item_sub, parent, false)
            val s = subs[position]
            v.findViewById<TextView>(R.id.subName).text = s.name.ifBlank { "بدون نام" }
            v.findViewById<TextView>(R.id.subInfo).text = if (s.isUrl) {
                "${SubscriptionStore.nodeCount(this@HubActivity, s)} کانفیگ • ${SubscriptionStore.ageLabel(this@HubActivity, s)}"
            } else {
                "لینک مستقیم • ۱ کانفیگ"
            }
            val sw = v.findViewById<Switch>(R.id.subSwitch)
            sw.setOnCheckedChangeListener(null)
            sw.isChecked = s.enabled
            sw.setOnCheckedChangeListener { _, checked ->
                SubscriptionStore.setEnabled(this@HubActivity, s.id, checked)
                nodesDirty = true
                reloadSubs()
            }
            v.findViewById<TextView>(R.id.subDelete).setOnClickListener {
                AlertDialog.Builder(this@HubActivity)
                    .setTitle("حذف")
                    .setMessage("«${s.name.ifBlank { "بدون نام" }}» حذف شود؟")
                    .setPositiveButton("حذف") { _, _ ->
                        SubscriptionStore.remove(this@HubActivity, s.id)
                        nodesDirty = true
                        reloadSubs()
                    }
                    .setNegativeButton("لغو", null)
                    .show()
            }
            return v
        }
    }

    // ======================= کانفیگ‌ها =======================
    private fun initNodes() {
        nodesStatus = findViewById(R.id.nodesStatusText)
        nodesPingButton = findViewById(R.id.nodesPingButton)
        val list = findViewById<ListView>(R.id.nodesList)
        nodesAdapter = NodeAdapter()
        list.adapter = nodesAdapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (position in 0 until shownNodes.size) {
                val data = Intent()
                    .putExtra(EXTRA_ACTION, ACTION_NODE)
                    .putExtra(EXTRA_INDEX, shownNodes[position].index)
                setResult(RESULT_OK, data)
                finish()
            }
        }
        findViewById<CheckBox>(R.id.nodesOnlyFav).setOnCheckedChangeListener { _, checked ->
            onlyFav = checked
            applyNodeFilter()
        }
        findViewById<EditText>(R.id.nodesSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                applyNodeFilter()
            }
        })
        nodesPingButton.setOnClickListener { runPingAll(null) }
    }

    private fun tagsOf(link: String): String {
        val sec = Regex("[?&]security=([^&#]+)").find(link)?.groupValues?.get(1)
        val type = Regex("[?&]type=([^&#]+)").find(link)?.groupValues?.get(1)
        return listOfNotNull(sec, type).joinToString(" • ")
    }

    private fun loadNodes() {
        nodesStatus.text = "در حال بارگذاری کانفیگ‌ها..."
        Thread {
            val raw = SubscriptionStore.combinedRaw(this)
            if (raw.isEmpty()) {
                runOnUiThread {
                    allNodes.clear()
                    shownNodes.clear()
                    sortedLinks = emptyList()
                    nodesAdapter.notifyDataSetChanged()
                    nodesStatus.text = "اشتراک فعالی نیست؛ در تب «اشتراک‌ها» اضافه یا فعال کنید."
                }
                return@Thread
            }
            val links = try {
                ConfigBuilder.extractAllLinksWithCache(this, raw)
            } catch (e: Throwable) {
                runOnUiThread { nodesStatus.text = "خطا در خواندن اشتراک: ${e.message}" }
                return@Thread
            }
            val sorted = ConfigBuilder.sortLinks(links)
            val items = ArrayList<NodeItem>()
            for ((i, link) in sorted.withIndex()) {
                val ap = ConfigBuilder.extractAddressPort(link) ?: continue
                items.add(NodeItem(i, ConfigBuilder.protocolName(link), ap.first, ap.second, tagsOf(link)))
            }
            val p = NodeStore.allPings(this)
            runOnUiThread {
                sortedLinks = sorted
                pings = p
                allNodes.clear()
                allNodes.addAll(items)
                nodesDirty = false
                applyNodeFilter()
            }
        }.start()
    }

    private fun applyNodeFilter() {
        val favs = NodeStore.favorites(this)
        val filtered = allNodes.filter { n ->
            (!onlyFav || favs.contains(n.key)) &&
                (query.isEmpty() ||
                    n.address.lowercase(Locale.ROOT).contains(query) ||
                    n.protocol.lowercase(Locale.ROOT).contains(query) ||
                    n.tags.lowercase(Locale.ROOT).contains(query))
        }
        val ordered = filtered.sortedWith(
            compareByDescending<NodeItem> { favs.contains(it.key) }
                .thenBy { pings[it.key] ?: Long.MAX_VALUE }
                .thenBy { it.index }
        )
        shownNodes.clear()
        shownNodes.addAll(ordered)
        nodesAdapter.notifyDataSetChanged()
        nodesStatus.text = "${shownNodes.size} کانفیگ از ${allNodes.size} • برای اتصال روی کانفیگ بزنید"
    }

    // پینگ همه کانفیگ‌ها؛ هم از تب کانفیگ‌ها و هم از تب تست استفاده می‌شود
    private fun runPingAll(onDone: ((List<NodePinger.Result>) -> Unit)?) {
        nodesPingButton.isEnabled = false
        nodesStatus.text = "در حال پینگ کانفیگ‌ها..."
        testPingResult.text = "در حال پینگ کانفیگ‌ها..."
        Thread {
            val links = if (sortedLinks.isNotEmpty()) {
                sortedLinks
            } else {
                val raw = SubscriptionStore.combinedRaw(this)
                if (raw.isEmpty()) emptyList()
                else try {
                    ConfigBuilder.sortLinks(ConfigBuilder.extractAllLinksWithCache(this, raw))
                } catch (_: Throwable) {
                    emptyList()
                }
            }
            if (links.isEmpty()) {
                runOnUiThread {
                    nodesPingButton.isEnabled = true
                    nodesStatus.text = "کانفیگی برای پینگ وجود ندارد."
                    testPingResult.text = "کانفیگی برای پینگ وجود ندارد؛ اول اشتراک اضافه کنید."
                }
                return@Thread
            }
            val results = NodePinger.pingAll(links, 3000)
            NodeStore.savePings(this, results)
            val p = NodeStore.allPings(this)
            runOnUiThread {
                sortedLinks = links
                pings = p
                nodesPingButton.isEnabled = true
                if (allNodes.isEmpty()) nodesDirty = true else applyNodeFilter()
                val open = results.count { it.success }
                nodesStatus.text = "پینگ کامل شد: $open از ${results.size} کانفیگ پورت باز دارند"
                onDone?.invoke(results)
            }
        }.start()
    }

    private inner class NodeAdapter : BaseAdapter() {
        override fun getCount(): Int = shownNodes.size
        override fun getItem(position: Int): Any = shownNodes[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: LayoutInflater.from(this@HubActivity).inflate(R.layout.item_node, parent, false)
            val n = shownNodes[position]
            v.findViewById<TextView>(R.id.nodeTitle).text = "${n.address}:${n.port}"
            v.findViewById<TextView>(R.id.nodeSubtitle).text =
                if (n.tags.isEmpty()) n.protocol else "${n.protocol} • ${n.tags}"
            val ms = pings[n.key]
            v.findViewById<TextView>(R.id.nodePing).text = if (ms != null) "$ms ms" else "—"
            val star = v.findViewById<TextView>(R.id.nodeStar)
            star.text = if (NodeStore.isFavorite(this@HubActivity, n.key)) "⭐" else "☆"
            star.setOnClickListener {
                NodeStore.toggleFavorite(this@HubActivity, n.key)
                applyNodeFilter()
            }
            return v
        }
    }

    // ======================= تست =======================
    private fun initTest() {
        testPingResult = findViewById(R.id.testPingResultText)
        testIpResult = findViewById(R.id.testIpResultText)

        findViewById<Button>(R.id.testSmartButton).setOnClickListener {
            if (SubscriptionStore.combinedRaw(this).isEmpty()) {
                Toast.makeText(this, "ابتدا یک اشتراک فعال اضافه کنید", Toast.LENGTH_SHORT).show()
            } else {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_ACTION, ACTION_SMART))
                finish()
            }
        }

        findViewById<Button>(R.id.testPingButton).setOnClickListener {
            runPingAll { results ->
                val best = results.filter { it.success }.sortedBy { it.pingMs ?: Long.MAX_VALUE }.take(5)
                testPingResult.text = if (best.isEmpty()) {
                    "هیچ کانفیگی پورت باز ندارد."
                } else {
                    "${results.count { it.success }} از ${results.size} کانفیگ پورت باز دارند. بهترین‌ها:\n" +
                        best.joinToString("\n") { "${it.address}:${it.port} — ${it.pingMs} ms" }
                }
            }
        }

        findViewById<Button>(R.id.testIpButton).setOnClickListener {
            if (!VpnState.connected && !XrayManager.isRunning) {
                testIpResult.text = "ابتدا به VPN وصل شوید."
                return@setOnClickListener
            }
            testIpResult.text = "در حال تست..."
            Thread {
                val msg = try {
                    "✅ اتصال برقرار است • IP خروجی: " + ProxyTester.testThroughSocks(timeoutMs = 8000)
                } catch (e: Throwable) {
                    "❌ " + ErrorTranslator.translate(e.message)
                }
                runOnUiThread { testIpResult.text = msg }
            }.start()
        }
    }

    companion object {
        const val EXTRA_ACTION = "hub_action"
        const val ACTION_NODE = "node"
        const val ACTION_SMART = "smart"
        const val EXTRA_INDEX = "node_index"
        const val EXTRA_TAB = "hub_tab"
    }
}
