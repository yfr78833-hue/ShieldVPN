package com.shieldvpn.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.wireguard.android.backend.Tunnel
import hev.htproxy.TProxyService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

object XrayEngine {
    internal val _state = MutableStateFlow(Tunnel.State.DOWN)
    val state: StateFlow<Tunnel.State> = _state

    @Volatile var connectedSinceMs: Long = 0L
    @Volatile var pendingXrayJson: String = ""
    @Volatile var lastError: String? = null
    @Volatile var totalRxBytes: Long = 0L
    @Volatile var totalTxBytes: Long = 0L
    @Volatile internal var controller: CoreController? = null

    fun pollTraffic(): Pair<Long, Long> {
        val raw = try {
            controller?.queryAllOutboundTrafficStats().orEmpty()
        } catch (_: Exception) { "" }
        if (raw.isNotBlank()) {
            raw.split(";").forEach { entry ->
                val parts = entry.split(",")
                if (parts.size == 3 && parts[0] == "proxy") {
                    val value = parts[2].toLongOrNull() ?: 0L
                    if (parts[1] == "downlink") totalRxBytes += value
                    else if (parts[1] == "uplink") totalTxBytes += value
                }
            }
        }
        return totalRxBytes to totalTxBytes
    }
}

class XrayVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.shieldvpn.app.XRAY_START"
        const val ACTION_STOP = "com.shieldvpn.app.XRAY_STOP"
        private const val CHANNEL_ID = "shieldvpn_xray_channel"
        private const val NOTIF_ID = 101
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tunFd: ParcelFileDescriptor? = null
    private val stopping = AtomicBoolean(false)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopXrayTunnel()
            return START_NOT_STICKY
        }
        stopping.set(false)
        startForeground(NOTIF_ID, buildNotification())
        scope.launch { startXrayTunnel() }
        return START_STICKY
    }

    private fun startXrayTunnel() {
        try {
            val xrayJson = XrayEngine.pendingXrayJson
            if (xrayJson.isBlank()) throw IllegalStateException("إعدادات Xray فارغة")

            val builder = Builder()
                .setSession("ShieldVPN Xray")
                .setMtu(8500)
                .addAddress("198.18.0.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")
                .addDisallowedApplication(packageName)

            val pfd = builder.establish() ?: throw IllegalStateException("تعذّر إنشاء واجهة الـ VPN")
            tunFd = pfd

            Libv2ray.initCoreEnv(filesDir.absolutePath, "")
            val core = Libv2ray.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long = 0L
                override fun shutdown(): Long {
                    if (!stopping.get()) stopXrayTunnel()
                    return 0L
                }
                override fun onEmitStatus(status: Long, msg: String?): Long = 0L
            })

            XrayEngine.controller = core
            XrayEngine.totalRxBytes = 0L
            XrayEngine.totalTxBytes = 0L
            XrayEngine.lastError = null

            core.startLoop(xrayJson, 0)

            val hevConfig = File(cacheDir, "hev_tun.yml")
            hevConfig.writeText(
                """
                tunnel:
                  name: tun0
                  mtu: 8500
                  multi-queue: false
                  ipv4: 198.18.0.1
                socks5:
                  port: 10808
                  address: 127.0.0.1
                  udp: 'udp'
                misc:
                  task-stack-size: 81920
                """.trimIndent()
            )
            TProxyService.TProxyStartService(hevConfig.absolutePath, pfd.fd)

            XrayEngine.connectedSinceMs = System.currentTimeMillis()
            XrayEngine._state.value = Tunnel.State.UP
        } catch (e: Exception) {
            XrayEngine.lastError = e.localizedMessage
            stopXrayTunnel()
        }
    }

    private fun stopXrayTunnel() {
        if (!stopping.compareAndSet(false, true)) return
        try { TProxyService.TProxyStopService() } catch (_: Exception) {}
        try { tunFd?.close(); tunFd = null } catch (_: Exception) {}
        try { XrayEngine.controller?.stopLoop(); XrayEngine.controller = null } catch (_: Exception) {}
        XrayEngine.connectedSinceMs = 0L
        XrayEngine._state.value = Tunnel.State.DOWN
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "ShieldVPN Tunnel", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ShieldVPN")
            .setContentText("متصل عبر Xray Tunnel")
            .setSmallIcon(R.drawable.ic_shield_vpn)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        stopXrayTunnel()
        scope.cancel()
        super.onDestroy()
    }
}
