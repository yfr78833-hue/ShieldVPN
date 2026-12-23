package com.shieldvpn.app

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder

object XrayLinkParser {

    fun isXrayConfig(raw: String): Boolean {
        val t = raw.trim()
        return t.startsWith("vless://", ignoreCase = true) ||
            t.startsWith("vmess://", ignoreCase = true) ||
            t.startsWith("trojan://", ignoreCase = true) ||
            t.startsWith("{")
    }

    fun toXrayJson(raw: String): String {
        val t = raw.trim()
        return when {
            t.startsWith("{") -> t
            t.startsWith("vless://", ignoreCase = true) -> buildFromVless(t)
            t.startsWith("trojan://", ignoreCase = true) -> buildFromTrojan(t)
            t.startsWith("vmess://", ignoreCase = true) -> buildFromVmess(t)
            else -> throw IllegalArgumentException("صيغة رابط Xray غير مدعومة")
        }
    }

    private fun buildFromVless(link: String): String {
        val uri = Uri.parse(link)
        val uuid = uri.userInfo ?: throw IllegalArgumentException("UUID مفقود")
        val host = uri.host ?: throw IllegalArgumentException("عنوان السيرفر مفقود")
        val port = if (uri.port > 0) uri.port else 443
        val enc = queryParam(uri, "encryption", "none")

        val outbound = JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vless")
            put("settings", JSONObject().apply {
                put("vnext", JSONArray().put(JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    put("users", JSONArray().put(JSONObject().apply {
                        put("id", uuid)
                        put("encryption", enc)
                        val flow = queryParam(uri, "flow", "")
                        if (flow.isNotEmpty()) put("flow", flow)
                    }))
                }))
            })
            put("streamSettings", buildStreamSettings(uri, host))
        }
        return wrapFullConfig(outbound)
    }

    private fun buildFromTrojan(link: String): String {
        val uri = Uri.parse(link)
        val password = uri.userInfo ?: throw IllegalArgumentException("كلمة المرور مفقودة")
        val host = uri.host ?: throw IllegalArgumentException("عنوان السيرفر مفقود")
        val port = if (uri.port > 0) uri.port else 443

        val outbound = JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "trojan")
            put("settings", JSONObject().apply {
                put("servers", JSONArray().put(JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    put("password", password)
                }))
            })
            put("streamSettings", buildStreamSettings(uri, host))
        }
        return wrapFullConfig(outbound)
    }

    private fun buildFromVmess(link: String): String {
        val b64 = link.removePrefix("vmess://").trim()
        val jsonStr = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
        val v = JSONObject(jsonStr)

        val host = v.getString("add")
        val port = v.optString("port", "443").toIntOrNull() ?: 443
        val uuid = v.getString("id")
        val net = v.optString("net", "tcp")
        val tls = v.optString("tls", "")
        val sni = v.optString("sni", "").ifBlank { v.optString("host", host) }
        val wsHost = v.optString("host", "")
        val path = v.optString("path", "/")
        val scy = v.optString("scy", "auto")

        val stream = JSONObject().apply {
            put("network", net)
            if (tls.equals("tls", ignoreCase = true)) {
                put("security", "tls")
                put("tlsSettings", JSONObject().apply {
                    put("serverName", sni)
                    put("allowInsecure", false)
                })
            } else {
                put("security", "none")
            }
            if (net == "ws") {
                put("wsSettings", JSONObject().apply {
                    put("path", path.ifBlank { "/" })
                    if (wsHost.isNotBlank()) put("headers", JSONObject().put("Host", wsHost))
                })
            } else if (net == "grpc") {
                put("grpcSettings", JSONObject().put("serviceName", path))
            }
        }

        val outbound = JSONObject().apply {
            put("tag", "proxy")
            put("protocol", "vmess")
            put("settings", JSONObject().apply {
                put("vnext", JSONArray().put(JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    put("users", JSONArray().put(JSONObject().apply {
                        put("id", uuid)
                        put("security", scy)
                    }))
                }))
            })
            put("streamSettings", stream)
        }
        return wrapFullConfig(outbound)
    }

    private fun buildStreamSettings(uri: Uri, defaultHost: String): JSONObject {
        val network = queryParam(uri, "type", "tcp")
        val security = queryParam(uri, "security", "none")
        val sni = queryParam(uri, "sni", "").ifBlank { queryParam(uri, "host", defaultHost) }
        val wsHost = queryParam(uri, "host", "")
        val path = queryParam(uri, "path", "/")
        val fp = queryParam(uri, "fp", "chrome")

        return JSONObject().apply {
            put("network", network)
            put("security", security)
            when (security.lowercase()) {
                "tls" -> put("tlsSettings", JSONObject().apply {
                    put("serverName", sni)
                    put("fingerprint", fp)
                })
                "reality" -> put("realitySettings", JSONObject().apply {
                    put("serverName", sni)
                    put("fingerprint", fp)
                    put("publicKey", queryParam(uri, "pbk", ""))
                    put("shortId", queryParam(uri, "sid", ""))
                    put("spiderX", queryParam(uri, "spx", "/"))
                })
            }
            when (network.lowercase()) {
                "ws" -> put("wsSettings", JSONObject().apply {
                    put("path", path.ifBlank { "/" })
                    if (wsHost.isNotBlank()) put("headers", JSONObject().put("Host", wsHost))
                })
                "httpupgrade" -> put("httpupgradeSettings", JSONObject().apply {
                    put("path", path.ifBlank { "/" })
                    if (wsHost.isNotBlank()) put("host", wsHost)
                })
                "grpc" -> put("grpcSettings", JSONObject().apply {
                    put("serviceName", queryParam(uri, "serviceName", ""))
                })
            }
        }
    }

    private fun queryParam(uri: Uri, key: String, fallback: String): String {
        val v = uri.getQueryParameter(key) ?: return fallback
        return try { URLDecoder.decode(v, "UTF-8") } catch (_: Exception) { v }
    }

    private fun wrapFullConfig(proxyOutbound: JSONObject): String {
        val root = JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("stats", JSONObject())
            put("policy", JSONObject().apply {
                put("levels", JSONObject().put("0", JSONObject().apply {
                    put("statsUserUplink", true)
                    put("statsUserDownlink", true)
                }))
                put("system", JSONObject().apply {
                    put("statsOutboundUplink", true)
                    put("statsOutboundDownlink", true)
                })
            })
            put("inbounds", JSONArray().put(JSONObject().apply {
                put("tag", "socks")
                put("port", 10808)
                put("listen", "127.0.0.1")
                put("protocol", "socks")
                put("settings", JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", true)
                })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray().put("http").put("tls"))
                })
            }))
            put("outbounds", JSONArray().apply {
                put(proxyOutbound)
                put(JSONObject().apply {
                    put("tag", "direct")
                    put("protocol", "freedom")
                })
            })
        }
        return root.toString()
    }
}
