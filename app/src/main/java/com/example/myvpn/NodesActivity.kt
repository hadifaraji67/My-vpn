package com.example.myvpn

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/** لیست دائمی نودهای اشتراک: علاقه‌مندی ⭐، آخرین پینگ ذخیره‌شده، جستجو و اتصال با یک لمس. */
class NodesActivity : AppCompatActivity() {

    private class NodeItem(
        val index: Int,          // اندیس در لیست مرتب‌شده (همان اندیس ConfigBuilder.parseWithIndex)
        val protocol: String,
        val address: String,
        val port: Int,
        val tags: String
    ) {
        val key: String get() = NodeStore.key(address, port)
    }

    private val all = ArrayList<NodeItem>()
    private val shown = ArrayList<NodeItem>()
    private var sortedLinks: List<String> = emptyList()
    private var pings: Map<String, Long> = emptyMap()
    private var onlyFav = false
    private var query = ""

    private lateinit var adapter: NodeAdapter
    private lateinit var statusText: TextView
    private lateinit var pingButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_nodes)

        findViewById<ImageButton>(R.id.nodesBackButton).setOnClickListener { finish() }
        statusText = findViewById(R.id.nodesStatusText)
        pingButton = findViewById(R.id.nodesPingButton)
        val list = findViewById<ListView>(R.id.nodesList)
        adapter = NodeAdapter()
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (position in 0 until shown.size) {
                val data = Intent().putExtra(EXTRA_INDEX, shown[position].index)
                setResult(RESULT_OK, data)
                finish()
            }
        }

        findViewById<CheckBox>(R.id.nodesOnlyFav).setOnCheckedChangeListener { _, checked ->
            onlyFav = checked
            applyFilter()
        }
        findViewById<EditText>(R.id.nodesSearch).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim()?.lowercase(Locale.ROOT) ?: ""
                applyFilter()
            }
        })
        pingButton.setOnClickListener { pingAll() }

        statusText.text = "در حال بارگذاری نودها..."
        loadNodes()
    }

    private fun tagsOf(link: String): String {
        val sec = Regex("[?&]security=([^&#]+)").find(link)?.groupValues?.get(1)
        val type = Regex("[?&]type=([^&#]+)").find(link)?.groupValues?.get(1)
        return listOfNotNull(sec, type).joinToString(" • ")
    }

    private fun loadNodes() {
        Thread {
            val raw = getSharedPreferences("myvpn_ui_prefs", MODE_PRIVATE)
                .getString("saved_link", "")?.trim() ?: ""
            if (raw.isEmpty()) {
                runOnUiThread { statusText.text = "هنوز اشتراکی ذخیره نشده؛ از منوی اشتراک وارد کنید." }
                return@Thread
            }
            val links = try {
                ConfigBuilder.extractAllLinksWithCache(this, raw)
            } catch (e: Throwable) {
                runOnUiThread { statusText.text = "خطا در خواندن اشتراک: ${e.message}" }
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
                all.clear()
                all.addAll(items)
                applyFilter()
            }
        }.start()
    }

    private fun applyFilter() {
        val favs = NodeStore.favorites(this)
        val filtered = all.filter { n ->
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
        shown.clear()
        shown.addAll(ordered)
        adapter.notifyDataSetChanged()
        statusText.text = "${shown.size} نود از ${all.size} • برای اتصال روی نود بزنید"
    }

    private fun pingAll() {
        if (sortedLinks.isEmpty()) return
        pingButton.isEnabled = false
        statusText.text = "در حال پینگ ${sortedLinks.size} نود..."
        val links = sortedLinks
        Thread {
            val results = NodePinger.pingAll(links, 3000)
            NodeStore.savePings(this, results)
            val p = NodeStore.allPings(this)
            val open = results.count { it.success }
            runOnUiThread {
                pings = p
                pingButton.isEnabled = true
                applyFilter()
                statusText.text = "پینگ کامل شد: $open نود پورت باز دارند • برای اتصال روی نود بزنید"
            }
        }.start()
    }

    private inner class NodeAdapter : BaseAdapter() {
        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: LayoutInflater.from(this@NodesActivity)
                .inflate(R.layout.item_node, parent, false)
            val n = shown[position]
            v.findViewById<TextView>(R.id.nodeTitle).text = "${n.address}:${n.port}"
            v.findViewById<TextView>(R.id.nodeSubtitle).text =
                if (n.tags.isEmpty()) n.protocol else "${n.protocol} • ${n.tags}"
            val ms = pings[n.key]
            v.findViewById<TextView>(R.id.nodePing).text = if (ms != null) "$ms ms" else "—"
            val star = v.findViewById<TextView>(R.id.nodeStar)
            star.text = if (NodeStore.isFavorite(this@NodesActivity, n.key)) "⭐" else "☆"
            star.setOnClickListener {
                NodeStore.toggleFavorite(this@NodesActivity, n.key)
                applyFilter()
            }
            return v
        }
    }

    companion object {
        const val EXTRA_INDEX = "node_index"
    }
}
