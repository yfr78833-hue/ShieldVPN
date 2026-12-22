package com.shieldvpn.app

import android.content.Context
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Statistics
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedReader
import java.io.StringReader

object VpnManager {
    private var backend: GoBackend? = null
    private val _state = MutableStateFlow(Tunnel.State.DOWN)
    val state: StateFlow<Tunnel.State> = _state
    var connectedSinceMs: Long = 0L
        private set

    private val tunnel = object : Tunnel {
        override fun getName(): String = "shieldvpn0"
        override fun onStateChange(newState: Tunnel.State) {
            _state.value = newState
            if (newState == Tunnel.State.UP && connectedSinceMs == 0L) {
                connectedSinceMs = System.currentTimeMillis()
            } else if (newState == Tunnel.State.DOWN) {
                connectedSinceMs = 0L
            }
        }
    }

    private fun getBackend(context: Context): GoBackend {
        return backend ?: GoBackend(context.applicationContext).also { backend = it }
    }

    fun connect(context: Context, rawConfig: String) {
        val config = Config.parse(BufferedReader(StringReader(rawConfig.trim())))
        val newState = getBackend(context).setState(tunnel, Tunnel.State.UP, config)
        _state.value = newState
        if (newState == Tunnel.State.UP) {
            connectedSinceMs = System.currentTimeMillis()
        }
    }

    fun disconnect(context: Context) {
        val newState = getBackend(context).setState(tunnel, Tunnel.State.DOWN, null)
        _state.value = newState
        connectedSinceMs = 0L
    }

    fun getStatistics(context: Context): Statistics? {
        return try {
            if (_state.value == Tunnel.State.UP) getBackend(context).getStatistics(tunnel) else null
        } catch (_: Exception) {
            null
        }
    }
}
