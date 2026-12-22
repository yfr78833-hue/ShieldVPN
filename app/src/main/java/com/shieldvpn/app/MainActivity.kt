package com.shieldvpn.app

import android.app.Activity
import android.content.Context
import android.net.VpnService
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import com.shieldvpn.app.databinding.ActivityMainBinding
import com.wireguard.android.backend.Tunnel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private var statsJob: Job? = null
    private var isBusy = false

    private val prefs by lazy {
        getSharedPreferences("shield_vpn_prefs", Context.MODE_PRIVATE)
    }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) startTunnel()
        else showToast("يجب منح إذن الـ VPN لبدء الاتصال.")
    }

    private val importConfigLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (content.isNotBlank()) {
                binding.etConfig.setText(content)
                saveConfig(content)
                showToast("تم استيراد الإعدادات بنجاح.")
            }
        } catch (e: Exception) {
            showToast("تعذّر قراءة الملف: ${e.localizedMessage}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.etConfig.setText(prefs.getString("wg_config", ""))

        binding.btnConnect.setOnClickListener {
            if (isBusy) return@setOnClickListener
            if (VpnManager.state.value == Tunnel.State.UP) stopTunnel() else requestPermissionAndConnect()
        }
        binding.btnImport.setOnClickListener {
            importConfigLauncher.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
        }
        binding.btnClear.setOnClickListener {
            binding.etConfig.setText("")
            saveConfig("")
        }
        lifecycleScope.launch {
            VpnManager.state.collect { state -> updateUiState(state) }
        }
    }

    private fun requestPermissionAndConnect() {
        val rawConfig = binding.etConfig.text.toString().trim()
        if (rawConfig.isEmpty()) {
            showToast("ألصق إعدادات WireGuard أو استورد ملف .conf أولاً.")
            return
        }
        saveConfig(rawConfig)
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) vpnPermissionLauncher.launch(prepareIntent) else startTunnel()
    }

    private fun startTunnel() {
        val rawConfig = binding.etConfig.text.toString().trim()
        isBusy = true
        binding.tvStatus.text = "جاري الاتصال..."
        binding.tvConnectLabel.text = "انتظر"
        setButtonTint(R.color.status_connecting)
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { VpnManager.connect(this@MainActivity, rawConfig) }
            } catch (e: Exception) {
                showToast("خطأ في الإعدادات أو الاتصال: ${e.localizedMessage}")
                updateUiState(Tunnel.State.DOWN)
            } finally {
                isBusy = false
            }
        }
    }

    private fun stopTunnel() {
        isBusy = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { VpnManager.disconnect(this@MainActivity) }
            } catch (e: Exception) {
                showToast("تعذّر قطع الاتصال: ${e.localizedMessage}")
            } finally {
                isBusy = false
            }
        }
    }

    private fun updateUiState(state: Tunnel.State) {
        if (state == Tunnel.State.UP) {
            binding.tvStatus.text = "متصل ومشفّر"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.status_connected))
            binding.tvConnectLabel.text = "قطع الاتصال"
            setButtonTint(R.color.status_connected)
            startStatsLoop()
        } else {
            binding.tvStatus.text = "غير متصل"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.tvConnectLabel.text = "اتصال"
            binding.tvTimer.text = "00:00:00"
            binding.tvDownload.text = "0 B"
            binding.tvUpload.text = "0 B"
            setButtonTint(R.color.status_disconnected)
            statsJob?.cancel()
        }
    }

    private fun setButtonTint(colorRes: Int) {
        ViewCompat.setBackgroundTintList(binding.btnConnect, ContextCompat.getColorStateList(this, colorRes))
    }

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = lifecycleScope.launch {
            while (isActive && VpnManager.state.value == Tunnel.State.UP) {
                val elapsedSec = ((System.currentTimeMillis() - VpnManager.connectedSinceMs) / 1000L).coerceAtLeast(0L)
                binding.tvTimer.text = String.format(Locale.US, "%02d:%02d:%02d", elapsedSec / 3600, (elapsedSec % 3600) / 60, elapsedSec % 60)
                val stats = withContext(Dispatchers.IO) { VpnManager.getStatistics(this@MainActivity) }
                if (stats != null) {
                    binding.tvDownload.text = formatBytes(stats.totalRx())
                    binding.tvUpload.text = formatBytes(stats.totalTx())
                }
                delay(1000L)
            }
        }
    }

    private fun formatBytes(bytes: Long): String {
        val kb = 1024.0
        val mb = kb * 1024
        val gb = mb * 1024
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.2f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    private fun saveConfig(config: String) {
        prefs.edit().putString("wg_config", config).apply()
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
