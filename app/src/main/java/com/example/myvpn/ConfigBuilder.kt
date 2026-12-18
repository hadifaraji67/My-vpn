package com.example.myvpn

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

    fun parse(input: String, fragmentEnabled: Boolean = true, rotate: Boolean = false): ParsedConfig {
        val links = extractAllLinks(input)
        if (links.isEmpty()) {
            throw IllegalArgumentException("لینک معتبر VLESS/VMess/Trojan/SS پیدا نشد")
        }

        val sorted = links.sortedByDescending { link ->
            var score = 0
            if (link.startsWith("vless://")) score += 100
            if (link.startsWith("trojan://")) score += 80
            if (link.startsWith("vmess://")) score += 70
            if (link.startsWith("ss://")) score += 40
            if (link.contains("security=reality")) score += 200
            if (link.contains("flow=xtls-rprx-vision")) score += 120
            if (link.contains("security=tls")) score += 60
            score
        }

        val hash = input.hashCode()
        if (hash != lastInputHash) {
            lastInputHash = hash
            currentIndex = 0
        } else if (rotate) {
            currentIndex = (currentIndex + 1) % sorted.size
        }

        val chosen = sorted[currentIndex]
        val built = when {
            chosen.startsWith("vless://") -> buildVless(chosen, fragmentEnabled)
            chosen.startsWith("vmess://") -> buildVmess(chosen, fragmentEnabled)
            chosen.startsWith("trojan://") -> buildTrojan(chosen, fragmentEnabled)
            chosen.startsWith("ss://") -> buildShadowsocks(chosen)
            else -> throw IllegalArgumentException("پروتکل پشتیبانی نمی‌شود")
        }

        return ParsedConfig(
            configJson = built.json,
            address = built.address,
            port = built.port,
            protocol = built.protocol,
            nodeIndex = currentIndex + 1,
            totalNodes = sorted.size
        )
    }

    private fun extractAllLinks(input: String): List<String> {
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
        fragmentEnabled: Boolean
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
                    put("headers", JSONObject().apply {
                        put("Host", host.ifEmpty { sni })
                    })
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
            })
            if (fragmentEnabled) {
                put("fragment", JSONObject().apply {
                    put("packets", "1-1")
                    put("length", "100-200")
                    put("interval", "1-1")
                })
            }
        }
    }

    private fun buildVless(link: String, fragmentEnabled: Boolean): Built {
        val uri = Uri.parse(link)
        val uuid = uri.userInfo ?: throw IllegalArgumentException("UUID ندارد")
        val address = uri.host ?: throw IllegalArgumentException("آدرس سرور ندارد")
        val port = if (uri.port > 0) uri.port else 443
        val params = uri.queryParameterNames.associateWith { uri.getQueryParameter(it) ?: "" }

        val security = params["security"] ?: "none"
        val flow = params["flow"] ?: ""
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
            net, security, sni, fp, pbk, sid, spx, path, host, alpn, insecure, serviceName, fragmentEnabled
        )

        val user = JSONObject().apply {
            put("id", uuid)
            put("encryption", params["encryption"] ?: "none")
            if (flow.isNotEmpty()) put("flow", flow)
        }

        val json = buildFullConfig("vless", address, port, user, stream)
        return Built(json, address, port, "VLESS/$security")
    }

    private fun buildVmess(link: String, fragmentEnabled: Boolean): Built {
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
            fragmentEnabled
        )

        val user = JSONObject().apply {
            put("id", uuid)
            put("alterId", obj.optInt("aid", 0))
            put("security", obj.optString("scy", "auto"))
        }

        val json = buildFullConfig("vmess", address, port, user, stream)
        return Built(json, address, port, "VMess")
    }

    private fun buildTrojan(link: String, fragmentEnabled: Boolean): Built {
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
            net, security, sni, fp, pbk, sid, spx, path, host, alpn, insecure, "", fragmentEnabled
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
                put("1.1.1.1")
                put("8.8.8.8")
            })
        })

        root.put("inbounds", JSONArray().apply {
            put(JSONObject().apply {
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
            put("settings", JSONObject().apply { put("network", "tcp") })
        }

        root.put("outbounds", JSONArray().apply {
            put(proxyOutbound)
            put(directOutbound)
            put(blockOutbound)
            put(dnsOutbound)
        })

        root.put("routing", JSONObject().apply {
            put("domainStrategy", "IPIfNonMatch")
            put("rules", JSONArray().apply {
                // DNS queries -> dns-out برای جلوگیری از DNS Poisoning
                put(JSONObject().apply {
                    put("type", "field")
                    put("inboundTag", JSONArray().apply { put("socks-in") })
                    put("port", "53")
                    put("outboundTag", "dns-out")
                })
                // دامنه‌های .ir مستقیم
                put(JSONObject().apply {
                    put("type", "field")
                    put("domain", JSONArray().apply { put("domain:.ir") })
                    put("outboundTag", "direct")
                })
                // IPهای خصوصی مستقیم
                put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray().apply {
                        put("127.0.0.0/8")
                        put("10.0.0.0/8")
                        put("172.16.0.0/12")
                        put("192.168.0.0/16")
                    })
                    put("outboundTag", "direct")
                })
            })
        })

        return root.toString(2)
    }
}
