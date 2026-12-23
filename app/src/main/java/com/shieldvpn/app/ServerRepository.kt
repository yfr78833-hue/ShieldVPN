package com.shieldvpn.app

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

object ServerRepository {

    const val SERVERS_JSON_URL =
        "https://raw.githubusercontent.com/yfr78833-hue/shieldvpn-servers/main/servers.json"

    suspend fun fetchServers(urlString: String = SERVERS_JSON_URL): List<VpnServer> =
        withContext(Dispatchers.IO) {
            val url = URL(urlString)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 10000
                requestMethod = "GET"
            }
            val response = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val root = JSONObject(response)
            val array = root.getJSONArray("servers")
            val list = mutableListOf<VpnServer>()

            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val rawOrEncoded = obj.getString("config").trim()
                list.add(
                    VpnServer(
                        id = obj.optString("id", "srv_$i"),
                        name = obj.optString("name", "Server $i"),
                        country = obj.optString("country", ""),
                        flag = obj.optString("flag", "🌐"),
                        type = obj.optString("type", "free"),
                        pingHost = obj.optString("pingHost", ""),
                        config = decodeConfigIfNeeded(rawOrEncoded)
                    )
                )
            }
            list
        }

    private fun decodeConfigIfNeeded(text: String): String {
        return if (text.startsWith("[Interface]", ignoreCase = true)) {
            text
        } else {
            try {
                String(Base64.decode(text, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: Exception) {
                text
            }
        }
    }

    suspend fun measurePing(host: String): Int = withContext(Dispatchers.IO) {
        if (host.isBlank()) return@withContext -1
        try {
            val start = System.currentTimeMillis()
            val addr = InetAddress.getByName(host)
            if (addr.isReachable(1500)) {
                return@withContext (System.currentTimeMillis() - start).toInt()
            }
            val startTcp = System.currentTimeMillis()
            Socket().use { socket ->
                socket.connect(InetSocketAddress(addr, 443), 1500)
            }
            (System.currentTimeMillis() - startTcp).toInt()
        } catch (_: Exception) {
            -1
        }
    }
}
