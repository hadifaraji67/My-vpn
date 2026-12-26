package com.example.myvpn

import android.content.Context
import android.net.ConnectivityManager
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * اتصال هوشمند: قبل از بالا آوردن تونل، پینگ TCP همه کانفیگ‌ها گرفته می‌شود و چند کانفیگ برتر
 * (علاقه‌مندی‌ها اولویت دارند) با یک Xray موقت و درخواست HTTPS واقعی تست می‌شوند.
 * اولین کانفیگی که اینترنت واقعی داد انتخاب می‌شود. این کار قبل از ساخت TUN انجام می‌شود،
 * پس ترافیک تست مستقیم از شبکه فعلی گوشی می‌رود.
 */
object SmartConnect {

    data class Found(val parsed: ParsedConfig, val exitIp: String, val speedKbps: Int = 0)

    private class TestResult(val ip: String, val speedKbps: Int)

    private const val TOTAL_BUDGET_MS = 150_000L
    private const val TEST_TIMEOUT_MS = 5000
    private const val WANT_HEALTHY = 3
    private const val FAST_ENOUGH_KBPS = 6000

    @Volatile var running: Boolean = false
    // «در حال راه‌اندازی VPN» بعد از پیدا شدن کانفیگ سالم تا لحظه‌ای که وضعیت متصل/خطا می‌رسد
    @Volatile var launching: Boolean = false
    // آخرین وضعیت جستجو؛ برای بازسازی UI وقتی کاربر از صفحه اصلی خارج و برمی‌گردد
    @Volatile var lastPercent: Int = 0
    @Volatile var lastMessage: String = ""
    @Volatile var cancelled: Boolean = false

    fun find(
        context: Context,
        raw: String,
        fragmentProfile: String,
        maxCandidates: Int,
        onProgress: (String) -> Unit,
        onLog: (String) -> Unit,
        onPercent: (Int) -> Unit = {}
    ): Found? {
        cancelled = false
        onPercent(3)
        val links = ConfigBuilder.extractAllLinksWithCache(context, raw)
        if (links.isEmpty()) return null
        val sorted = ConfigBuilder.sortLinks(links)

        onProgress("اتصال هوشمند: پینگ ${sorted.size} کانفیگ...")
        val pings = NodePinger.pingAll(sorted, 2500)
        NodeStore.savePings(context, pings)
        onPercent(14)
        val alive = pings.filter { it.success }
        onLog("[Smart] ${alive.size}/${pings.size} کانفیگ پورت باز دارند")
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
        // ترتیب تست: آخرین کانفیگ سالم، علاقه‌مندی‌ها، کانفیگ‌هایی که اخیراً شکست نخورده‌اند،
        // نوع کانفیگی که بیشتر موفق بوده، و در آخر کم‌پینگ‌ترین‌ها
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
        var healthy = 0
        var best: Found? = null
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
            onPercent(14 + (66 * tested / maxCandidates).coerceAtMost(66))
            onProgress("اتصال هوشمند: تست کانفیگ $tested از $maxCandidates (${r.address})")
            val res = testNode(context, parsed, onLog)
            NodeStore.markSmartResult(context, NodeStore.key(parsed.address, parsed.port), res != null)
            NodeStore.recordProfile(context, tagOf(r), res != null)
            if (res != null) {
                val mbps = String.format(java.util.Locale.US, "%.1f", res.speedKbps / 1000.0)
                onLog("[Smart] کانفیگ سالم: ${parsed.address}:${parsed.port} • IP ${res.ip} • سرعت تقریبی $mbps Mbps")
                val f = Found(parsed, res.ip, res.speedKbps)
                if (best == null || f.speedKbps > best.speedKbps) best = f
                healthy++
                // کانفیگ به‌اندازه کافی سریع یا سه کانفیگ سالم پیدا شد: ادامه نمی‌دهیم
                if (res.speedKbps >= FAST_ENOUGH_KBPS || healthy >= WANT_HEALTHY) break
            } else {
                onLog("[Smart] کانفیگ جواب نداد: ${parsed.address}:${parsed.port}")
            }
        }
        val chosen = best
        if (chosen != null) {
            onPercent(86)
            NodeStore.setLastGoodNode(context, NodeStore.key(chosen.parsed.address, chosen.parsed.port))
            if (healthy > 1) onLog("[Smart] سریع‌ترین بین $healthy کانفیگ سالم انتخاب شد")
        }
        return chosen
    }

    private fun testNode(context: Context, parsed: ParsedConfig, onLog: (String) -> Unit): TestResult? {
        try {
            XrayManager.stop()
            Thread.sleep(300)
            if (cancelled) return null
            val cfg = resolveBootstrap(context, parsed.configJson)
            XrayManager.start(context, cfg, { ok, msg ->
                if (!ok) {
                    // آخرین خط خطای مفید خود Xray را نشان می‌دهیم (کلید/پارامتر نامعتبر و ...)
                    val reason = msg.lines().map { it.trim() }.filter { it.isNotEmpty() }
                        .lastOrNull { it.contains("fail", true) || it.contains("error", true) || it.contains("invalid", true) }
                        ?: msg.lines().lastOrNull { it.isNotBlank() }?.trim() ?: ""
                    onLog("[Smart] Xray راه نیفتاد: ${reason.take(170)}")
                }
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
            if (ip.isBlank()) return null
            return TestResult(ip, measureSpeedKbps())
        } catch (t: Throwable) {
            onLog("[Smart] ${parsed.address}:${parsed.port} خطا: ${t.javaClass.simpleName}: ${t.message?.lines()?.firstOrNull()?.take(120)}")
            return null
        } finally {
            try { XrayManager.stop() } catch (_: Throwable) {}
            try { Thread.sleep(300) } catch (_: Throwable) {}
        }
    }

    // سرعت دانلود تقریبی (kbit/s) با دریافت یک فایل کوچک از طریق پروکسی؛ اگر ناموفق بود 0 برمی‌گردد
    private fun measureSpeedKbps(): Int {
        return try {
            val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 10808))
            val conn = java.net.URL("https://speed.cloudflare.com/__down?bytes=500000")
                .openConnection(proxy) as java.net.HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 6000
            val t0 = System.nanoTime()
            var total = 0L
            conn.inputStream.use { ins ->
                val buf = ByteArray(16384)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (System.nanoTime() - t0 > 8_000_000_000L) break
                }
            }
            conn.disconnect()
            val secs = (System.nanoTime() - t0) / 1e9
            if (total < 50_000L || secs <= 0.0) 0 else ((total * 8 / 1000.0) / secs).toInt()
        } catch (_: Throwable) {
            0
        }
    }

    // دامنه کانفیگ را با شبکه فعال اندروید به IPv4 تبدیل می‌کند (SNI/Host دست‌نخورده می‌ماند)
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
                target = if (settings.has("address")) {
                    settings                          // فرمت جدید Xray (settings تخت)
                } else if (vnext != null && vnext.length() > 0) {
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
