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
            throw IllegalArgumentException("لینک معتبر VLESS یا VMess پیدا نشد")
        }

        val sorted = links.sortedByDescending { link ->
            var score = 0
            if (link.startsWith("vless://")) score += 10
            if (link.contains("security=reality")) score += 100
            if (link.contains("flow=xtls-rprx-vision")) score += 50
            if (link.contains("security=tls")) score += 20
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
        val (json, addr, port, proto) = when {
            chosen.startsWith("vless://") -> buildVless(chosen, fragmentEnabled)
            chosen.startsWith("vmess://") -> buildVmess(chosen, fragmentEnabled)
            else -> throw IllegalArgumentException("پروتکل پشتیبانی نمی‌شود")
        }

        return ParsedConfig(
            configJson = json,
            address = addr,
            port = port,
            protocol = proto,
            nodeIndex = currentIndex + 1,
            totalNodes = sorted.size
        )
    }

    private fun extractAllLinks(input: String): List<String> {
        var text = input.trim()

        if (text.startsWith("http://") || text.startsWith("https://")) {
            text = URL(text).openStream().bufferedReader().use { it.readText() }.trim()
        }

        if (text.startsWith("vless://") || text.startsWith("vmess://")) {
            return listOf(text)
        }

        val decoded = tryDecodeBase64(text)
        return decoded.lines()
            .map { it.trim() }
            .filter { it.startsWith("vless://") || it.startsWith("vmess://") }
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
                if (s.contains("vless://") || s.contains("vmess://")) {
                    return s
                }
            } catch (_: Exception) {
            }
        }
        return input
    }

    private fun buildVless(link: String, fragmentEnabled: Boolean): Quad {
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
        val net = params["type"] ?: "tcp"

        val stream = JSONObject().apply {
            put("network", net)
            put("security", security)
            if (security == "reality") {
                put("realitySettings", JSONObject().apply {
                    put("serverName", sni)
                    put("fingerprint", fp)
                    put("publicKey", pbk)
                    put("shortId", sid)
                    put("spiderX", "/")
                })
            } else if (security == "tls") {
                put("tlsSettings", JSONObject().apply {
                    put("serverName", sni)
                    put("allowInsecure", false)
                })
            }
            if (net == "ws") {
                put("wsSettings", JSONObject().apply {
                    put("path", params["path"] ?: "/")
                    put("headers", JSONObject().apply {
                        put("Host", params["host"] ?: sni)
                    })
                })
            }
            if (fragmentEnabled) {
                put("fragment", JSONObject().apply {
                    put("packets", "tlshello")
                    put("length", "100-200")
                    put("interval", "1-1")
                })
            }
        }

        val user = JSONObject().apply {
            put("id", uuid)
            put("encryption", params["encryption"] ?: "none")
            if (flow.isNotEmpty()) put("flow", flow)
        }

        val json = buildFullConfig("vless", address, port, user, stream)
        return Quad(json, address, port, "VLESS/$security")
    }

    private fun buildVmess(link: String, fragmentEnabled: Boolean): Quad {
        val b64 = link.removePrefix("vmess://").trim()
        val jsonStr = String(Base64.decode(b64, Base64.DEFAULT))
        val obj = JSONObject(jsonStr)

        val address = obj.optString("add")
        val port = obj.optInt("port", 443)
        val uuid = obj.optString("id")
        val sni = obj.optString("sni", obj.optString("host", address))
        val tls = obj.optString("tls", "")
        val net = obj.optString("net", "tcp")

        val stream = JSONObject().apply {
            put("network", net)
            put("security", if (tls == "tls") "tls" else "none")
            if (tls == "tls") {
                put("tlsSettings", JSONObject().apply {
                    put("serverName", sni)
                    put("allowInsecure", false)
                })
            }
            if (net == "ws") {
                put("wsSettings", JSONObject().apply {
                    put("path", obj.optString("path", "/"))
                    put("headers", JSONObject().apply {
                        put("Host", obj.optString("host", sni))
                    })
                })
            }
            if (fragmentEnabled) {
                put("fragment", JSONObject().apply {
                    put("packets", "tlshello")
                    put("length", "100-200")
                    put("interval", "1-1")
                })
            }
        }

        val user = JSONObject().apply {
            put("id", uuid)
            put("alterId", obj.optInt("aid", 0))
            put("security", obj.optString("scy", "auto"))
        }

        val json = buildFullConfig("vmess", address, port, user, stream)
        return Quad(json, address, port, "VMess")
    }

    private data class Quad(val json: String, val address: String, val port: Int, val protocol: String)

    private fun buildFullConfig(
        outboundProtocol: String,
        serverAddress: String,
        serverPort: Int,
        userObject: JSONObject,
        streamSettings: JSONObject
    ): String {
        val root = JSONObject()

        // لاگ info تا علت خطاها روی UI دیده شود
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
            put("protocol", outboundProtocol)
            put("settings", JSONObject().apply {
                put("vnext", JSONArray().apply {
                    put(JSONObject().apply {
                        put("address", serverAddress)
                        put("port", serverPort)
                        put("users", JSONArray().apply { put(userObject) })
                    })
                })
            })
            put("streamSettings", streamSettings)
        }

        val directOutbound = JSONObject().apply {
            put("tag", "direct")
            put("protocol", "freedom")
            put("settings", JSONObject().apply {
                put("domainStrategy", "UseIPv4")
            })
        }

        val blockOutbound = JSONObject().apply {
            put("tag", "block")
            put("protocol", "blackhole")
        }

        root.put("outbounds", JSONArray().apply {
            put(proxyOutbound)
            put(directOutbound)
            put(blockOutbound)
        })

        root.put("routing", JSONObject().apply {
            put("domainStrategy", "IPIfNonMatch")
            put("rules", JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "field")
                    put("domain", JSONArray().apply {
                        put("domain:.ir")
                    })
                    put("outboundTag", "direct")
                })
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
