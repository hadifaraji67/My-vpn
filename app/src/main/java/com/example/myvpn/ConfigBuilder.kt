package com.example.myvpn

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL

object ConfigBuilder {

    // دانلود لینک اشتراک (در صورت HTTP بودن) و پیدا کردن اولین نود VLESS/VMess معتبر
    fun resolveInputToLink(rawInput: String): String {
        var text = rawInput.trim()

        // اگر لینک http/https است، محتوای اشتراک را دانلود کن
        if (text.startsWith("http://") || text.startsWith("https://")) {
            text = URL(text).openStream().bufferedReader().use { it.readText() }.trim()
        }

        // اگر مستقیم vless:// یا vmess:// است همان را برگردان
        if (text.startsWith("vless://") || text.startsWith("vmess://")) {
            return text
        }

        // تلاش برای Base64 decode (DEFAULT و URL_SAFE و بدون شکستن خط)
        val decoded = tryDecodeBase64(text)
        val lines = decoded.lines().map { it.trim() }.filter { it.isNotEmpty() }

        val links = lines.filter {
            it.startsWith("vless://") || it.startsWith("vmess://")
        }
        if (links.isEmpty()) {
            throw IllegalArgumentException("لینک معتبر VLESS یا VMess پیدا نشد")
        }

        // ترجیح نود VLESS با Reality یا Vision؛ در غیر این صورت اولین نود
        return links.firstOrNull {
            it.startsWith("vless://") && (it.contains("security=reality") || it.contains("flow=xtls-rprx-vision"))
        } ?: links.first()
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
        // شاید بدون Base64 باشد
        return input
    }

    fun parseLinkOrSub(input: String, fragmentEnabled: Boolean = true): String {
        val link = resolveInputToLink(input)
        return when {
            link.startsWith("vless://") -> buildVless(link, fragmentEnabled)
            link.startsWith("vmess://") -> buildVmess(link, fragmentEnabled)
            else -> throw IllegalArgumentException("فعلاً فقط VLESS و VMess پشتیبانی می‌شود")
        }
    }

    private fun buildVless(link: String, fragmentEnabled: Boolean): String {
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

        return buildFullConfig(
            outboundProtocol = "vless",
            serverAddress = address,
            serverPort = port,
            userObject = user,
            streamSettings = stream
        )
    }

    private fun buildVmess(link: String, fragmentEnabled: Boolean): String {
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

        return buildFullConfig(
            outboundProtocol = "vmess",
            serverAddress = address,
            serverPort = port,
            userObject = user,
            streamSettings = stream
        )
    }

    private fun buildFullConfig(
        outboundProtocol: String,
        serverAddress: String,
        serverPort: Int,
        userObject: JSONObject,
        streamSettings: JSONObject
    ): String {
        val root = JSONObject()

        root.put("log", JSONObject().apply { put("loglevel", "warning") })

        root.put("dns", JSONObject().apply {
            put("servers", JSONArray().apply {
                put("https://8.8.8.8/dns-query")
                put("https://1.1.1.1/dns-query")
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
                put("domainStrategy", "UseIP")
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
