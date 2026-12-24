package com.example.myvpn

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

data class ParsedConfig(
    val configJson: String,
    val address: String,
    val port: Int,
    val protocol: String,
    val nodeIndex: Int,
    val totalNodes: Int
)

object ConfigBuilder {

    private var lastInputHash = 0
    private var currentIndex = 0

    fun parse(
        context: Context?,
        input: String,
        fragmentProfile: String = "normal",
        rotate: Boolean = false
    ): ParsedConfig {
        val links = extractAllLinksWithCache(context, input)
        if (links.isEmpty()) throw IllegalArgumentException("لینک معتبر VLESS/VMess/Trojan/SS پیدا نشد")
        val sorted = sortLinks(links)
        val hash = input.hashCode()
        if (hash != lastInputHash) {
            lastInputHash = hash
            currentIndex = 0
        } else if (rotate) {
            currentIndex = (currentIndex + 1) % sorted.size
        }
        return parseWithIndex(context, input, currentIndex, fragmentProfile, skipInvalid = true)
    }

    fun parseWithIndex(
        context: Context?,
        input: String,
        index: Int,
        fragmentProfile: String = "normal",
        skipInvalid: Boolean = false
    ): ParsedConfig {
        val links = extractAllLinksWithCache(context, input)
        if (links.isEmpty()) throw IllegalArgumentException("لینک معتبر VLESS/VMess/Trojan/SS پیدا نشد")
        val sorted = sortLinks(links)
        val actualIndex = index.coerceIn(0, sorted.size - 1)
        // اتصال خودکار: اگر کانفیگ انتخابی نامعتبر بود (مثلاً VLESS بدون TLS روی IP عمومی)، کانفیگ معتبر بعدی را برمی‌دارد.
        // انتخاب دستی کاربر: خطا را همان‌جا نشان می‌دهد.
        val attempts = if (skipInvalid) sorted.size else 1
        var firstError: Throwable? = null
        for (offset in 0 until attempts) {
            val tryIndex = (actualIndex + offset) % sorted.size
            try {
                val built = buildLink(sorted[tryIndex], fragmentProfile)
                if (offset > 0) currentIndex = tryIndex
                return ParsedConfig(
                    configJson = built.json,
                    address = built.address,
                    port = built.port,
                    protocol = built.protocol,
                    nodeIndex = tryIndex + 1,
                    totalNodes = sorted.size
                )
            } catch (e: IllegalArgumentException) {
                if (firstError == null) firstError = e
            }
        }
        throw firstError ?: IllegalArgumentException("کانفیگ معتبری پیدا نشد")
    }

    fun extractAllLinks(input: String): List<String> {
        var text = input.trim()
        if (text.startsWith("http://") || text.startsWith("https://")) {
            text = URL(text).openStream().bufferedReader().use { it.readText() }.trim()
        }
        val prefixes = listOf("vless://", "vmess://", "trojan://", "ss://")
        if (prefixes.any { text.startsWith(it) }) {
            return text.lines().map { it.trim() }.filter { l -> prefixes.any { l.startsWith(it) } }
        }
        val decoded = tryDecodeBase64(text)
        return decoded.lines()
            .map { it.trim() }
            .filter { l -> prefixes.any { l.startsWith(it) } }
            .distinct()
    }

    fun extractAllLinksWithCache(context: Context?, input: String): List<String> {
        val trimmed = input.trim()

        // چند اشتراک/لینک در خط‌های جدا: نتیجه همه ادغام می‌شود
        val lines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.size > 1) {
            val merged = LinkedHashSet<String>()
            var firstError: Throwable? = null
            for (line in lines) {
                try {
                    merged.addAll(extractAllLinksWithCache(context, line))
                } catch (e: Throwable) {
                    if (firstError == null) firstError = e
                }
            }
            if (merged.isEmpty() && firstError != null) throw firstError
            return merged.toList()
        }

        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return extractAllLinks(trimmed)
        }

        // اگر ورودی URL است، ابتدا کش را چک کن
        if (context != null && SubscriptionCache.isFreshUrl(context, trimmed)) {
            val cached = SubscriptionCache.loadForUrl(context, trimmed)
            if (cached.isNotEmpty()) {
                return cached
            }
        }

        // تلاش برای دریافت تازه
        try {
            val links = extractAllLinks(trimmed)
            if (context != null && links.isNotEmpty()) {
                SubscriptionCache.save(context, trimmed, links)
            }
            return links
        } catch (e: Throwable) {
            // اگر آنلاین شکست خورد، از کش قدیمی استفاده کن
            if (context != null) {
                val cached = SubscriptionCache.loadForUrl(context, trimmed)
                if (cached.isNotEmpty()) {
                    return cached
                }
            }
            throw e
        }
    }

    fun sortLinks(links: List<String>): List<String> {
        return links.sortedByDescending { link ->
            var score = 0
            if (link.startsWith("vless://")) score += 100
            if (link.startsWith("trojan://")) score += 80
            if (link.startsWith("vmess://")) score += 70
            if (link.startsWith("ss://")) score += 40
            if (link.contains("security=reality")) score += 200
            if (link.contains("flow=xtls-rprx-vision")) score += 120
            if (link.contains("security=tls")) score += 60
            // VLESS بدون TLS/Reality رمزنگاری ندارد؛ آخر لیست می‌رود
            if (link.startsWith("vless://") &&
                !link.contains("security=tls") && !link.contains("security=reality")
            ) score -= 150
            score
        }
    }

    fun protocolName(link: String): String = when {
        link.startsWith("vless://") -> "VLESS"
        link.startsWith("vmess://") -> "VMess"
        link.startsWith("trojan://") -> "Trojan"
        link.startsWith("ss://") -> "SS"
        else -> "?"
    }

    fun extractAddressPort(link: String): Pair<String, Int>? {
        return try {
            when {
                link.startsWith("vless://") || link.startsWith("trojan://") -> {
                    val uri = Uri.parse(link)
                    val host = uri.host ?: return null
                    val port = if (uri.port > 0) uri.port else 443
                    Pair(host, port)
                }
                link.startsWith("vmess://") -> {
                    val b64 = link.removePrefix("vmess://").trim()
                    val obj = JSONObject(String(Base64.decode(b64, Base64.DEFAULT)))
                    val host = obj.optString("add")
                    if (host.isEmpty()) null else Pair(host, obj.optInt("port", 443))
                }
                link.startsWith("ss://") -> {
                    var body = link.removePrefix("ss://").substringBefore("#").substringBefore("?")
                    if (body.contains("@")) {
                        val hostPort = body.split("@", limit = 2)[1]
                        val hp = hostPort.split(":", limit = 2)
                        Pair(hp[0], hp[1].toInt())
                    } else {
                        val decoded = try {
                            String(Base64.decode(body, Base64.URL_SAFE or Base64.NO_PADDING), Charsets.UTF_8)
                        } catch (e: Exception) {
                            try {
                                String(Base64.decode(body, Base64.DEFAULT), Charsets.UTF_8)
                            } catch (e2: Exception) {
                                body
                            }
                        }
                        val atIdx = decoded.lastIndexOf('@')
                        val hostPort = decoded.substring(atIdx + 1)
                        val hp = hostPort.split(":", limit = 2)
                        Pair(hp[0], hp[1].toInt())
                    }
                }
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun tryDecodeBase64(input: String): String {
        val clean = input.replace("\\s+".toRegex(), "")
        val variants = listOf(
            Base64.DEFAULT,
            Base64.NO_WRAP,
            Base64.URL_SAFE or Base64.NO_WRAP
        )
        for (flags in variants) {
            try {
                val bytes = Base64.decode(clean, flags)
                val s = String(bytes, Charsets.UTF_8)
                if (s.contains("://")) return s
            } catch (_: Exception) {
            }
        }
        return input
    }

    private data class Built(val json: String, val address: String, val port: Int, val protocol: String)

    private fun buildLink(link: String, fragmentProfile: String): Built {
        return when {
            link.startsWith("vless://") -> buildVless(link, fragmentProfile)
            link.startsWith("vmess://") -> buildVmess(link, fragmentProfile)
            link.startsWith("trojan://") -> buildTrojan(link, fragmentProfile)
            link.startsWith("ss://") -> buildShadowsocks(link)
            else -> throw IllegalArgumentException("پروتکل پشتیبانی نمی‌شود")
        }
    }

    private fun buildStream(
        net: String,
        security: String,
        sni: String,
        fp: String,
        pbk: String,
        sid: String,
        spx: String,
        path: String,
        host: String,
        alpn: String,
        insecure: Boolean,
        serviceName: String,
        fragmentProfile: String
    ): JSONObject {
        return JSONObject().apply {
            put("network", net)
            put("security", security)
            if (security == "reality") {
                put("realitySettings", JSONObject().apply {
                    put("serverName", sni)
                    put("fingerprint", fp.ifEmpty { "chrome" })
                    put("publicKey", pbk)
                    put("shortId", sid)
                    put("spiderX", spx)
                })
            } else if (security == "tls") {
                put("tlsSettings", JSONObject().apply {
                    put("serverName", sni)
                    put("allowInsecure", insecure)
                    if (alpn.isNotEmpty()) {
                        put("alpn", JSONArray().apply {
                            alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { put(it) }
                        })
                    }
                })
            }
            when (net) {
                "ws" -> put("wsSettings", JSONObject().apply {
                    put("path", path.ifEmpty { "/" })
                    put("host", host.ifEmpty { sni })
                })
                "grpc" -> put("grpcSettings", JSONObject().apply {
                    put("serviceName", serviceName.ifEmpty { path.trimStart('/') })
                })
                "httpupgrade" -> put("httpupgradeSettings", JSONObject().apply {
                    put("path", path.ifEmpty { "/" })
                    put("host", host.ifEmpty { sni })
                })
            }
            put("sockopt", JSONObject().apply {
                put("domainStrategy", "UseIPv4")
                // keep-alive: شبکه‌های موبایل اتصال بیکار را بعد از مدتی می‌بُرند
                put("tcpKeepAliveIdle", 45)
                put("tcpKeepAliveInterval", 30)
            })
            if (FragmentProfiles.enabled(fragmentProfile)) {
                val p = FragmentProfiles.getById(fragmentProfile)
                put("fragment", JSONObject().apply {
                    put("packets", p.packets)
                    put("length", p.length)
                    put("interval", p.interval)
                })
            }
        }
    }

    private fun isPublicIpLiteral(host: String): Boolean {
        val isIpv4Literal = host.matches(Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$"))
        val isIpv6Literal = host.contains(":") && host.matches(Regex("^[0-9a-fA-F:]+$"))
        if (!isIpv4Literal && !isIpv6Literal) return false
        return try {
            val ip = java.net.InetAddress.getByName(host)
            if (ip !is java.net.Inet4Address && ip !is java.net.Inet6Address) return false
            if (ip.isAnyLocalAddress || ip.isLoopbackAddress || ip.isLinkLocalAddress || ip.isSiteLocalAddress) return false
            if (ip is java.net.Inet6Address) {
                val first = ip.address[0].toInt() and 0xff
                return (first and 0xfe) != 0xfc // fc00::/7 is unique-local
            }
            val b = ip.address.map { it.toInt() and 0xff }
            !(b[0] == 10 || b[0] == 127 || (b[0] == 172 && b[1] in 16..31) ||
                (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254) ||
                (b[0] == 100 && b[1] in 64..127) || b[0] == 0)
        } catch (_: Throwable) {
            false // Domain names are allowed; this check is only for literal IP addresses.
        }
    }

    private fun buildVless(link: String, fragmentProfile: String): Built {
        val uri = Uri.parse(link)
        val uuid = uri.userInfo ?: throw IllegalArgumentException("UUID ندارد")
        val address = uri.host ?: throw IllegalArgumentException("آدرس سرور ندارد")
        val port = if (uri.port > 0) uri.port else 443
        val params = uri.queryParameterNames.associateWith { uri.getQueryParameter(it) ?: "" }

        val security = (params["security"] ?: "none").lowercase()
        val flow = params["flow"] ?: ""
        require(port in 1..65535) { "پورت VLESS نامعتبر است" }
        require(uuid.matches(Regex("(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"))) {
            "UUID سرور VLESS نامعتبر است"
        }
        require(security in setOf("none", "tls", "reality")) { "نوع امنیت VLESS پشتیبانی نمی‌شود: $security" }
        if (security == "none" && isPublicIpLiteral(address)) {
            throw IllegalArgumentException("VLESS بدون TLS/Reality روی IP عمومی مجاز نیست؛ این کانفیگ را بررسی کنید")
        }
        if (security == "reality") {
            require(params["pbk"].orEmpty().isNotBlank()) { "کلید عمومی Reality (pbk) وجود ندارد" }
            require(params["fp"].orEmpty().ifBlank { "chrome" }.isNotBlank()) { "Fingerprint مربوط به Reality نامعتبر است" }
        }
        val sni = params["sni"] ?: params["host"] ?: address
        val fp = params["fp"] ?: "chrome"
        val pbk = params["pbk"] ?: ""
        val sid = params["sid"] ?: ""
        val spx = params["spx"] ?: "/"
        val net = params["type"] ?: "tcp"
        val path = params["path"] ?: "/"
        val host = params["host"] ?: sni
        val alpn = params["alpn"] ?: ""
        val insecure = params["allowInsecure"] == "1" || params["insecure"] == "1"
        val serviceName = params["serviceName"] ?: ""

        val stream = buildStream(
            net, security, sni, fp, pbk, sid, spx, path, host, alpn, insecure, serviceName, fragmentProfile
        )

        val user = JSONObject().apply {
            put("id", uuid)
            put("encryption", params["encryption"] ?: "none")
            if (flow.isNotEmpty()) put("flow", flow)
        }

        val json = buildFullConfig("vless", address, port, user, stream)
        return Built(json, address, port, "VLESS/$security")
    }

    private fun buildVmess(link: String, fragmentProfile: String): Built {
        val b64 = link.removePrefix("vmess://").trim()
        val jsonStr = String(Base64.decode(b64, Base64.DEFAULT))
        val obj = JSONObject(jsonStr)

        val address = obj.optString("add")
        val port = obj.optInt("port", 443)
        val uuid = obj.optString("id")
        val sni = obj.optString("sni", obj.optString("host", address))
        val tls = obj.optString("tls", "")
        val net = obj.optString("net", "tcp")
        val path = obj.optString("path", "/")
        val host = obj.optString("host", sni)

        val stream = buildStream(
            net,
            if (tls == "tls") "tls" else "none",
            sni,
            "chrome",
            "",
            "",
            "/",
            path,
            host,
            "",
            false,
            "",
            fragmentProfile
        )

        val user = JSONObject().apply {
            put("id", uuid)
            put("alterId", obj.optInt("aid", 0))
            put("security", obj.optString("scy", "auto"))
        }

        val json = buildFullConfig("vmess", address, port, user, stream)
        return Built(json, address, port, "VMess")
    }

    private fun buildTrojan(link: String, fragmentProfile: String): Built {
        val uri = Uri.parse(link)
        val password = uri.userInfo ?: throw IllegalArgumentException("پسورد Trojan ندارد")
        val address = uri.host ?: throw IllegalArgumentException("آدرس سرور ندارد")
        val port = if (uri.port > 0) uri.port else 443
        val params = uri.queryParameterNames.associateWith { uri.getQueryParameter(it) ?: "" }

        val security = params["security"] ?: "tls"
        val sni = params["sni"] ?: params["host"] ?: address
        val fp = params["fp"] ?: "chrome"
        val pbk = params["pbk"] ?: ""
        val sid = params["sid"] ?: ""
        val spx = params["spx"] ?: "/"
        val net = params["type"] ?: "tcp"
        val path = params["path"] ?: "/"
        val host = params["host"] ?: sni
        val alpn = params["alpn"] ?: ""
        val insecure = params["allowInsecure"] == "1" || params["insecure"] == "1"

        val stream = buildStream(
            net, security, sni, fp, pbk, sid, spx, path, host, alpn, insecure, "", fragmentProfile
        )

        val settings = JSONObject().apply {
            put("servers", JSONArray().apply {
                put(JSONObject().apply {
                    put("address", address)
                    put("port", port)
                    put("password", password)
                })
            })
        }

        val json = buildFullConfigRaw("trojan", settings, stream)
        return Built(json, address, port, "Trojan/$security")
    }

    private fun buildShadowsocks(link: String): Built {
        var body = link.removePrefix("ss://")
        body = body.substringBefore("#")
        body = body.substringBefore("?")

        val address: String
        val port: Int
        val method: String
        val password: String

        if (body.contains("@")) {
            val parts = body.split("@", limit = 2)
            val userInfoRaw = parts[0]
            val hostPort = parts[1]
            val userInfo = decodeMaybeBase64(userInfoRaw)
            val up = userInfo.split(":", limit = 2)
            method = up[0]
            password = up.getOrElse(1) { "" }
            val hp = hostPort.split(":", limit = 2)
            address = hp[0]
            port = hp[1].toInt()
        } else {
            val decoded = decodeMaybeBase64(body)
            val atIdx = decoded.lastIndexOf('@')
            val userInfo = decoded.substring(0, atIdx)
            val hostPort = decoded.substring(atIdx + 1)
            val up = userInfo.split(":", limit = 2)
            method = up[0]
            password = up.getOrElse(1) { "" }
            val hp = hostPort.split(":", limit = 2)
            address = hp[0]
            port = hp[1].toInt()
        }

        val settings = JSONObject().apply {
            put("servers", JSONArray().apply {
                put(JSONObject().apply {
                    put("address", address)
                    put("port", port)
                    put("method", method)
                    put("password", password)
                })
            })
        }

        val json = buildFullConfigRaw("shadowsocks", settings, null)
        return Built(json, address, port, "Shadowsocks/$method")
    }

    private fun decodeMaybeBase64(s: String): String {
        return try {
            String(Base64.decode(s, Base64.URL_SAFE or Base64.NO_PADDING), Charsets.UTF_8)
        } catch (_: Exception) {
            try {
                String(Base64.decode(s, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: Exception) {
                s
            }
        }
    }

    private fun buildFullConfig(
        protocol: String,
        address: String,
        port: Int,
        user: JSONObject,
        stream: JSONObject
    ): String {
        val settings = JSONObject().apply {
            put("vnext", JSONArray().apply {
                put(JSONObject().apply {
                    put("address", address)
                    put("port", port)
                    put("users", JSONArray().apply { put(user) })
                })
            })
        }
        return buildFullConfigRaw(protocol, settings, stream)
    }

    private fun buildFullConfigRaw(
        protocol: String,
        proxySettings: JSONObject,
        stream: JSONObject?
    ): String {
        val root = JSONObject()
        root.put("log", JSONObject().apply { put("loglevel", "info") })

        root.put("dns", JSONObject().apply {
            put("servers", JSONArray().apply {
                // Use plain DNS over UDP for bootstrap. The previous DoH endpoints
                // were failing TLS validation on some Android devices, while the
                // localhost fallback pointed to ::1:53 where no resolver listens.
                put("1.1.1.1")
                put("8.8.8.8")
            })
            put("queryStrategy", "UseIPv4")
        })

        root.put("inbounds", JSONArray().apply {
            put(JSONObject().apply {
                put("tag", "socks-in")
                put("port", 10808)
                put("listen", "127.0.0.1")
                put("protocol", "socks")
                put("settings", JSONObject().apply { put("udp", true) })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray().apply {
                        put("http")
                        put("tls")
                        put("quic")
                    })
                })
            })
        })

        val proxyOutbound = JSONObject().apply {
            put("tag", "proxy")
            put("protocol", protocol)
            put("settings", proxySettings)
            if (stream != null) {
                put("streamSettings", stream)
            } else {
                put("streamSettings", JSONObject().apply {
                    put("sockopt", JSONObject().apply { put("domainStrategy", "UseIPv4") })
                })
            }
        }

        val directOutbound = JSONObject().apply {
            put("tag", "direct")
            put("protocol", "freedom")
            put("streamSettings", JSONObject().apply {
                put("sockopt", JSONObject().apply { put("domainStrategy", "UseIPv4") })
            })
        }

        val blockOutbound = JSONObject().apply {
            put("tag", "block")
            put("protocol", "blackhole")
        }

        val dnsOutbound = JSONObject().apply {
            put("tag", "dns-out")
            put("protocol", "dns")
        }

        root.put("outbounds", JSONArray().apply {
            put(proxyOutbound)
            put(directOutbound)
            put(blockOutbound)
            put(dnsOutbound)
        })

        root.put("routing", JSONObject().apply {
            put("domainStrategy", "AsIs")
            put("rules", JSONArray().apply {
                // درخواست‌های DNS گوشی توسط خود Xray جواب داده می‌شود (DoH)، نه UDP از طریق پروکسی
                put(JSONObject().apply {
                    put("type", "field")
                    put("inboundTag", JSONArray().apply { put("socks-in") })
                    put("port", "53")
                    put("outboundTag", "dns-out")
                })
                // VLESS با flow=xtls-rprx-vision ترافیک UDP/443 (QUIC) را رد می‌کند؛ بلاک مستقیم باعث
                // می‌شود برنامه‌ها سریع به TCP برگردند. برای بقیه کانفیگ‌ها QUIC از پروکسی عبور می‌کند.
                if (proxySettings.toString().contains("xtls-rprx-vision")) {
                    put(JSONObject().apply {
                        put("type", "field")
                        put("inboundTag", JSONArray().apply { put("socks-in") })
                        put("network", "udp")
                        put("port", "443")
                        put("outboundTag", "block")
                    })
                }
                // جلوگیری از نشت IPv6 (بلاک کامل)
                put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray().apply { put("::/0") })
                    put("outboundTag", "block")
                })
                // Keep bootstrap DNS requests on the underlying network. This avoids
                // routing the resolver through the proxy whose hostname it must resolve.
                put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray().apply {
                        put("1.1.1.1/32")
                        put("8.8.8.8/32")
                    })
                    // فقط DNS ساده؛ DoH/DoT به این IPها از پروکسی می‌گذرد
                    put("port", "53")
                    put("outboundTag", "direct")
                })
                // IPهای داخلی و خصوصی مستقیم
                put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray().apply {
                        put("geoip:private")
                        put("geoip:ir")
                    })
                    put("outboundTag", "direct")
                })
                // دامنه‌های .ir مستقیم
                put(JSONObject().apply {
                    put("type", "field")
                    put("domain", JSONArray().apply {
                        put("domain:ir")
                    })
                    put("outboundTag", "direct")
                })
            })
        })

        return root.toString(2)
    }
}
