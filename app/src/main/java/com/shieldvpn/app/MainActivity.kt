package com.shieldvpn.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.net.VpnService
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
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
    private var prevRxBytes = 0L
    private var prevTxBytes = 0L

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
                val isXray = XrayLinkParser.isXrayConfig(content)
                saveSelectedServer(
                    config = content,
                    name = if (isXray) "ملف Xray مستورد" else "ملف WireGuard (.conf)",
                    flag = "📄",
                    badge = if (isXray) "XRAY • MANUAL" else "WIREGUARD • MANUAL",
                    pingText = "-- ms"
                )
                showToast("تم استيراد الإعدادات بنجاح.")
            }
        } catch (e: Exception) {
            showToast("تعذّرت قراءة الملف: ${e.localizedMessage}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        renderSelectedServerCard()

        binding.btnConnect.setOnClickListener {
            if (isBusy) return@setOnClickListener
            if (VpnManager.state.value == Tunnel.State.UP) stopTunnel()
            else requestPermissionAndConnect()
        }

        binding.cardServerSelector.setOnClickListener {
            if (VpnManager.state.value == Tunnel.State.UP) {
                showToast("اقطع الاتصال أولاً لتغيير السيرفر.")
                return@setOnClickListener
            }
            openServerPicker()
        }

        binding.btnMenu.setOnClickListener {
            if (VpnManager.state.value == Tunnel.State.UP) {
                showToast("اقطع الاتصال أولاً لتغيير السيرفر.")
            } else {
                openServerPicker()
            }
        }

        binding.cardModeSelector.setOnClickListener { showManualPasteDialog() }
        binding.btnQuickCustom.setOnClickListener { showManualPasteDialog() }
        binding.btnAdvanced.setOnClickListener { showAdvancedMenu() }

        lifecycleScope.launch {
            VpnManager.state.collect { state ->
                updateUiState(state)
            }
        }
    }

    private fun isValidConfig(raw: String): Boolean {
        return raw.contains("[Interface]", ignoreCase = true) || XrayLinkParser.isXrayConfig(raw)
    }

    private fun openServerPicker() {
        ServerPickerBottomSheet(ServerRepository.SERVERS_JSON_URL) { server ->
            val pingLabel = if (server.pingMs >= 0) "${server.pingMs} ms" else "-- ms"
            val tag = if (server.isVip) "VIP 👑" else "FREE"
            val engine = if (XrayLinkParser.isXrayConfig(server.config)) "XRAY" else "WIREGUARD"
            saveSelectedServer(
                config = server.config,
                name = server.name,
                flag = server.flag,
                badge = "$tag • $engine",
                pingText = pingLabel
            )
            if (!isValidConfig(server.config)) {
                showToast("تم اختيار ${server.name} — ضع رابط vless/vmess أو ملف WireGuard في GitHub.")
            }
        }.show(supportFragmentManager, "server_picker")
    }

    private fun showAdvancedMenu() {
        val options = arrayOf(
            "اختيار سيرفر من القائمة",
            "استيراد ملف إعدادات من الجهاز",
            "لصق رابط (VLESS / VMess / Trojan) أو WireGuard",
            "مسح الإعدادات المحفوظة"
        )
        AlertDialog.Builder(this)
            .setTitle("خيارات ShieldVPN")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openServerPicker()
                    1 -> importConfigLauncher.launch(arrayOf("*/*"))
                    2 -> showManualPasteDialog()
                    3 -> {
                        prefs.edit().clear().apply()
                        renderSelectedServerCard()
                        showToast("تم مسح الإعدادات.")
                    }
                }
            }
            .show()
    }

    private fun showManualPasteDialog() {
        val input = EditText(this).apply {
            hint = "vless://... أو vmess://... أو [Interface]"
            setText(prefs.getString("wg_config", ""))
            minLines = 4
        }
        AlertDialog.Builder(this)
            .setTitle("إعداد مخصص (Custom)")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    val isXray = XrayLinkParser.isXrayConfig(text)
                    saveSelectedServer(
                        config = text,
                        name = if (isXray) "سيرفر Xray مخصص" else "إعداد WireGuard مخصص",
                        flag = "🛠️",
                        badge = if (isXray) "CUSTOM • XRAY" else "CUSTOM • WG",
                        pingText = "-- ms"
                    )
                    showToast("تم حفظ الإعداد المخصص.")
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun saveSelectedServer(
        config: String,
        name: String,
        flag: String,
        badge: String,
        pingText: String
    ) {
        prefs.edit()
            .putString("wg_config", config)
            .putString("srv_name", name)
            .putString("srv_flag", flag)
            .putString("srv_badge", badge)
            .putString("srv_ping", pingText)
            .apply()
        renderSelectedServerCard()
    }

    private fun renderSelectedServerCard() {
        val raw = prefs.getString("wg_config", "").orEmpty().trim()
        val isXray = XrayLinkParser.isXrayConfig(raw)
        binding.tvSelectedFlag.text = prefs.getString("srv_flag", "🌐")
        binding.tvSelectedName.text = prefs.getString("srv_name", "اضغط لاختيار السيرفر")
        binding.tvSelectedBadge.text = prefs.getString("srv_badge", "Cloud Servers (Free / VIP)")
        val ping = prefs.getString("srv_ping", "-- ms")
        binding.tvInfoBar.text = "Ping: $ping   |   Duration: 00:00:00"
        binding.tvModeBadge.text = when {
            raw.isEmpty() -> "READY"
            isXray -> "XRAY TUNNEL"
            else -> "WIREGUARD"
        }
        binding.tvEngineName.text = if (isXray) "المحرك النشط: Xray Core" else "المحرك النشط: WireGuard"
    }

    private fun requestPermissionAndConnect() {
        val rawConfig = prefs.getString("wg_config", "").orEmpty().trim()
        if (!isValidConfig(rawConfig)) {
            showToast("اختر سيرفراً جاهزاً أو الصق رابطاً في Custom أولاً.")
            openServerPicker()
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) vpnPermissionLauncher.launch(prepareIntent) else startTunnel()
    }

    private fun startTunnel() {
        val rawConfig = prefs.getString("wg_config", "").orEmpty().trim()
        isBusy = true
        binding.tvStatus.text = "Connecting..."
        binding.tvStatus.setTextColor(Color.parseColor("#F59E0B"))
        binding.tvConnectLabel.text = "Wait..."
        binding.btnConnect.setBackgroundResource(R.drawable.bg_xu_ring_connecting)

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
            binding.tvStatus.text = "Connected"
            binding.tvStatus.setTextColor(Color.parseColor("#00E676"))
            binding.tvConnectLabel.text = "Stop"
            binding.btnConnect.setBackgroundResource(R.drawable.bg_xu_ring_active)
            prevRxBytes = 0L
            prevTxBytes = 0L
            startStatsLoop()
        } else {
            statsJob?.cancel()
            statsJob = null
            prevRxBytes = 0L
            prevTxBytes = 0L
            binding.speedGraphView.clear()
            binding.tvSpeedRate.text = "0 B/s"
            binding.tvStatus.text = "Disconnected"
            binding.tvStatus.setTextColor(Color.parseColor("#94A3B8"))
            binding.tvConnectLabel.text = "Start"
            binding.tvTimer.text = "00:00:00"
            binding.tvRx.text = "0 B ⬇"
            binding.tvTx.text = "⬆ 0 B"
            val ping = prefs.getString("srv_ping", "-- ms")
            binding.tvInfoBar.text = "Ping: $ping   |   Duration: 00:00:00"
            binding.btnConnect.setBackgroundResource(R.drawable.bg_xu_ring_idle)
        }
    }

    private fun startStatsLoop() {
        statsJob?.cancel()
        statsJob = lifecycleScope.launch {
            while (isActive && VpnManager.state.value == Tunnel.State.UP) {
                val elapsedSec = ((System.currentTimeMillis() - VpnManager.connectedSinceMs) / 1000L).coerceAtLeast(0L)
                val h = elapsedSec / 3600
                val m = (elapsedSec % 3600) / 60
                val s = elapsedSec % 60
                val timeStr = String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
                binding.tvTimer.text = timeStr
                val ping = prefs.getString("srv_ping", "-- ms")
                binding.tvInfoBar.text = "Ping: $ping   |   Duration: $timeStr"

                val (rx, tx) = withContext(Dispatchers.IO) { VpnManager.getTrafficStats(this@MainActivity) }
                val rxSpeed = (rx - prevRxBytes).coerceAtLeast(0L)
                val txSpeed = (tx - prevTxBytes).coerceAtLeast(0L)
                prevRxBytes = rx
                prevTxBytes = tx

                binding.speedGraphView.addSample(rxSpeed, txSpeed)
                binding.tvSpeedRate.text = "${formatBytes(rxSpeed)}/s"
                binding.tvRx.text = "${formatBytes(rx)} ⬇"
                binding.tvTx.text = "⬆ ${formatBytes(tx)}"
                delay(1000L)
            }
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    private fun showToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
