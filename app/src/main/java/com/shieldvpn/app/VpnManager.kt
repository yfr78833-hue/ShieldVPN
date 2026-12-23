package com.shieldvpn.app

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Statistics
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.StringReader

object VpnManager {

    private enum class EngineType { WIREGUARD, XRAY }

    private var activeEngine: EngineType = EngineType.WIREGUARD
    private var backend: GoBackend? = null
    private val _state = MutableStateFlow(Tunnel.State.DOWN)
    val state: StateFlow<Tunnel.State> = _state

    var connectedSinceMs: Long = 0L
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        scope.launch {
            XrayEngine.state.collect { xState ->
                if (activeEngine == EngineType.XRAY) {
                    connectedSinceMs = XrayEngine.connectedSinceMs
                    _state.value = xState
                }
            }
        }
    }

    private val tunnel = object : Tunnel {
        override fun getName(): String = "shieldvpn0"
        override fun onStateChange(newState: Tunnel.State) {
            if (activeEngine == EngineType.WIREGUARD) {
                _state.value = newState
                if (newState == Tunnel.State.UP && connectedSinceMs == 0L) {
                    connectedSinceMs = System.currentTimeMillis()
                } else if (newState == Tunnel.State.DOWN) {
                    connectedSinceMs = 0L
                }
            }
        }
    }

    @Synchronized
    private fun getBackend(context: Context): GoBackend {
        return backend ?: GoBackend(context.applicationContext).also { backend = it }
    }

    suspend fun connect(context: Context, rawConfig: String) {
        val trimmed = rawConfig.trim()
        if (XrayLinkParser.isXrayConfig(trimmed)) {
            activeEngine = EngineType.XRAY
            XrayEngine.lastError = null
            XrayEngine.pendingXrayJson = XrayLinkParser.toXrayJson(trimmed)

            val intent = Intent(context, XrayVpnService::class.java).apply {
                action = XrayVpnService.ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)

            repeat(40) {
                if (XrayEngine.state.value == Tunnel.State.UP) return
                val err = XrayEngine.lastError
                if (err != null) throw IllegalStateException(err)
                delay(100L)
            }
            if (XrayEngine.state.value != Tunnel.State.UP) {
                throw IllegalStateException(XrayEngine.lastError ?: "انتهت مهلة بدء Xray")
            }
        } else {
            activeEngine = EngineType.WIREGUARD
            val config = Config.parse(BufferedReader(StringReader(trimmed)))
            val newState = getBackend(context).setState(tunnel, Tunnel.State.UP, config)
            _state.value = newState
            if (newState == Tunnel.State.UP) {
                connectedSinceMs = System.currentTimeMillis()
            }
        }
    }

    fun disconnect(context: Context) {
        if (activeEngine == EngineType.XRAY) {
            val intent = Intent(context, XrayVpnService::class.java).apply {
                action = XrayVpnService.ACTION_STOP
            }
            context.startService(intent)
            connectedSinceMs = 0L
            _state.value = Tunnel.State.DOWN
        } else {
            val newState = getBackend(context).setState(tunnel, Tunnel.State.DOWN, null)
            _state.value = newState
            connectedSinceMs = 0L
        }
    }

    fun getStatistics(context: Context): Statistics? {
        return try {
            if (activeEngine == EngineType.WIREGUARD && _state.value == Tunnel.State.UP) {
                getBackend(context).getStatistics(tunnel)
            } else null
        } catch (_: Exception) {
            null
        }
    }

    fun getTrafficStats(context: Context): Pair<Long, Long> {
        return if (activeEngine == EngineType.XRAY) {
            XrayEngine.pollTraffic()
        } else {
            val stats = getStatistics(context)
            (stats?.totalRx() ?: 0L) to (stats?.totalTx() ?: 0L)
        }
    }
}
