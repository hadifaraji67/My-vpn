package com.example.myvpn

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

object ConfigBuilder {

    fun parseLinkOrSub(input: String, fragmentEnabled: Boolean = true): String {
        val raw = input.trim()
        val link = if (raw.startsWith("vless://") || raw.startsWith("vmess://") || raw.startsWith("trojan://")) {
            raw
        } else {
            // اگر لینک اشتراک Base64 باشد
            val decoded = try {
                String(Base64.decode(raw, Base64.DEFAULT))
            } catch (e: Exception) {
                raw
            }
            decoded.lines().firstOrNull {
                it.startsWith("vless://") || it.startsWith("vmess://") || it.startsWith("trojan://")
            } ?: throw IllegalArgumentException("لینک معتبر VLESS/VMess پیدا نشد")
        }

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
                    put("interval", "10-20")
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
                    put("interval", "10-20")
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

        // لاگ
        root.put("log", JSONObject().apply { put("loglevel", "warning") })

        // DNS تمیز برای ایران
        root.put("dns", JSONObject().apply {
            put("servers", JSONArray().apply {
                put("1.1.1.1")
                put("8.8.8.8")
            })
        })

        // ورودی SOCKS محلی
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

        // خروجی‌ها: پروکسی + مستقیم + بلاک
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

        // مسیریابی: سایت‌های ایرانی مستقیم، بقیه از تونل
        root.put("routing", JSONObject().apply {
            put("domainStrategy", "IPIfNonMatch")
            put("rules", JSONArray().apply {
                // دامنه‌های .ir مستقیم
                put(JSONObject().apply {
                    put("type", "field")
                    put("domain", JSONArray().apply {
                        put("domain:.ir")
                        put("geosite:category-ir")
                    })
                    put("outboundTag", "direct")
                })
                // IPهای خصوصی مستقیم
                put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray().apply {
                        put("geoip:private")
                    })
                    put("outboundTag", "direct")
                })
            })
        })

        return root.toString(2)
    }
}
