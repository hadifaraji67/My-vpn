package com.example.myvpn

import android.content.Context
import android.net.ConnectivityManager
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * اتصال هوشمند: قبل از بالا آوردن تونل، پینگ TCP همه نودها گرفته می‌شود و چند نود برتر
 * (علاقه‌مندی‌ها اولویت دارند) با یک Xray موقت و درخواست HTTPS واقعی تست می‌شوند.
 * اولین نودی که اینترنت واقعی داد انتخاب می‌شود. این کار قبل از ساخت TUN انجام می‌شود،
 * پس ترافیک تست مستقیم از شبکه فعلی گوشی می‌رود.
 */
object SmartConnect {

    data class Found(val parsed: ParsedConfig, val exitIp: String)

    private const val TOTAL_BUDGET_MS = 150_000L
    private const val TEST_TIMEOUT_MS = 5000

    @Volatile var running: Boolean = false
    @Volatile var cancelled: Boolean = false

    fun find(
        context: Context,
        raw: String,
        fragmentProfile: String,
        maxCandidates: Int,
        onProgress: (String) -> Unit,
        onLog: (String) -> Unit
    ): Found? {
        cancelled = false
        val links = ConfigBuilder.extractAllLinksWithCache(context, raw)
        if (links.isEmpty()) return null
        val sorted = ConfigBuilder.sortLinks(links)

        onProgress("اتصال هوشمند: پینگ ${sorted.size} نود...")
        val pings = NodePinger.pingAll(sorted, 2500)
        NodeStore.savePings(context, pings)
        val alive = pings.filter { it.success }
        onLog("[Smart] ${alive.size}/${pings.size} نود پورت باز دارند")
        if (alive.isEmpty() || cancelled) return null

        val favs = NodeStore.favorites(context)
        val lastGood = NodeStore.lastGoodNode(context)
        val failed = NodeStore.recentlyFailed(context)
        val scores = HashMap<String, Double>()
        fun tagOf(r: NodePinger.Result): String {
            val link = sorted.getOrNull(r.linkIndex) ?: return "unknown"
            val sec = Regex("[?&]security=([^&#]+)").find(link)?.groupValues?.get(1) ?: "none"
            val type = Regex("[?&]type=([^&#]+)").find(link)?.groupValues?.get(1) ?: "tcp"
            return "$sec|$type"
        }
        fun scoreOf(r: NodePinger.Result): Double =
            scores.getOrPut(tagOf(r)) { NodeStore.profileScore(context, tagOf(r)) }
        // ترتیب تست: آخرین نود سالم، علاقه‌مندی‌ها، نودهایی که اخیراً شکست نخورده‌اند،
        // نوع نودی که بیشتر موفق بوده، و در آخر کم‌پینگ‌ترین‌ها
        val ordered = alive.sortedWith(
            compareByDescending<NodePinger.Result> { NodeStore.key(it.address, it.port) == lastGood }
                .thenByDescending { favs.contains(NodeStore.key(it.address, it.port)) }
                .thenBy { failed.contains(NodeStore.key(it.address, it.port)) }
                .thenByDescending { scoreOf(it) }
                .thenBy { it.pingMs ?: Long.MAX_VALUE }
        )
        val deadline = System.currentTimeMillis() + TOTAL_BUDGET_MS

        val seen = HashSet<String>()
        var tested = 0
        for (r in ordered) {
            if (cancelled) return null
            if (tested >= maxCandidates) break
            if (System.currentTimeMillis() > deadline) {
                onLog("[Smart] زمان جستجو تمام شد")
                break
            }
            if (!seen.add(NodeStore.key(r.address, r.port))) continue

            val parsed = try {
                ConfigBuilder.parseWithIndex(context, raw, r.linkIndex, fragmentProfile)
            } catch (e: Throwable) {
                onLog("[Smart] رد شد ${r.address}:${r.port}: ${e.message}")
                continue
            }
            tested++
            onProgress("اتصال هوشمند: تست نود $tested از $maxCandidates (${r.address})")
            val ip = testNode(context, parsed, onLog)
            NodeStore.markSmartResult(context, NodeStore.key(parsed.address, parsed.port), ip != null)
            NodeStore.recordProfile(context, tagOf(r), ip != null)
            if (ip != null) {
                NodeStore.setLastGoodNode(context, NodeStore.key(parsed.address, parsed.port))
                onLog("[Smart] نود سالم پیدا شد: ${parsed.address}:${parsed.port} • IP خروجی $ip")
                return Found(parsed, ip)
            }
            onLog("[Smart] نود جواب نداد: ${parsed.address}:${parsed.port}")
        }
        return null
    }

    private fun testNode(context: Context, parsed: ParsedConfig, onLog: (String) -> Unit): String? {
        try {
            XrayManager.stop()
            Thread.sleep(300)
            if (cancelled) return null
            val cfg = resolveBootstrap(context, parsed.configJson)
            XrayManager.start(context, cfg, { ok, _ ->
                if (!ok) onLog("[Smart] Xray راه نیفتاد")
            }, { _ -> })

            var ready = false
            for (i in 0 until 40) {
                if (cancelled) return null
                try {
                    Socket().use { s -> s.connect(InetSocketAddress("127.0.0.1", 10808), 150) }
                    ready = true
                    break
                } catch (_: Throwable) {
                    Thread.sleep(150)
                }
            }
            if (!ready) return null
            val ip = ProxyTester.testThroughSocks(timeoutMs = TEST_TIMEOUT_MS)
            return ip.takeIf { it.isNotBlank() }
        } catch (t: Throwable) {
            onLog("[Smart] ${parsed.address}:${parsed.port} خطا: ${t.javaClass.simpleName}: ${t.message}")
            return null
        } finally {
            try { XrayManager.stop() } catch (_: Throwable) {}
            try { Thread.sleep(300) } catch (_: Throwable) {}
        }
    }

    // دامنه سرور را با شبکه فعال اندروید به IPv4 تبدیل می‌کند (SNI/Host دست‌نخورده می‌ماند)
    private fun resolveBootstrap(context: Context, configJson: String): String {
        return try {
            val root = JSONObject(configJson)
            val outbounds = root.optJSONArray("outbounds") ?: return configJson
            var target: JSONObject? = null
            for (i in 0 until outbounds.length()) {
                val ob = outbounds.optJSONObject(i) ?: continue
                if (ob.optString("tag") != "proxy") continue
                val settings = ob.optJSONObject("settings") ?: break
                val vnext = settings.optJSONArray("vnext")
                target = if (vnext != null && vnext.length() > 0) {
                    vnext.optJSONObject(0)
                } else {
                    settings.optJSONArray("servers")?.optJSONObject(0)
                }
                break
            }
            val t = target ?: return configJson
            val host = t.optString("address").trim()
            if (host.isEmpty() || host.matches(Regex("^[0-9.]+$")) || host.contains(':')) return configJson
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork
            val all = try {
                if (active != null) active.getAllByName(host) else InetAddress.getAllByName(host)
            } catch (_: Throwable) {
                emptyArray<InetAddress>()
            }
            val v4 = all.firstOrNull { it is Inet4Address } ?: return configJson
            t.put("address", v4.hostAddress)
            root.toString()
        } catch (_: Throwable) {
            configJson
        }
    }
}
