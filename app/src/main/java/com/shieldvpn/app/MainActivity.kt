package com.shieldvpn.app

import android.app.Activity
import android.content.Context
import android.net.VpnService
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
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
                saveSelectedServer(
                    config = content,
                    name = "ملف مستورد (.conf)",
                    flag = "📄",
                    badge = "MANUAL",
                    pingText = "إعداد يدوي للمحترفين"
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

        binding.btnAdvanced.setOnClickListener {
            showAdvancedMenu()
        }

        lifecycleScope.launch {
            VpnManager.state.collect { state ->
                updateUiState(state)
            }
        }
    }

    private fun openServerPicker() {
        ServerPickerBottomSheet(ServerRepository.SERVERS_JSON_URL) { server ->
            val pingLabel = if (server.pingMs >= 0) "${server.pingMs} ms" else "جاهز للاتصال"
            saveSelectedServer(
                config = server.config,
                name = server.name,
                flag = server.flag,
                badge = if (server.isVip) "VIP 👑" else "FREE",
                pingText = pingLabel
            )
            if (!server.config.contains("[Interface]", ignoreCase = true)) {
                showToast("تم اختيار ${server.name} — ضع إعدادات WireGuard الحقيقية في GitHub للاتصال.")
            }
        }.show(supportFragmentManager, "server_picker")
    }

    private fun showAdvancedMenu() {
        val options = arrayOf(
            "استيراد ملف .conf من الجهاز",
            "لصق إعدادات WireGuard يدوياً",
            "مسح الإعدادات المحفوظة"
        )
        AlertDialog.Builder(this)
            .setTitle("إعدادات المحترفين")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> importConfigLauncher.launch(arrayOf("*/*"))
                    1 -> showManualPasteDialog()
                    2 -> {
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
            hint = "[Interface]\nPrivateKey = ..."
            setText(prefs.getString("wg_config", ""))
            minLines = 5
        }
        AlertDialog.Builder(this)
            .setTitle("لصق إعدادات WireGuard")
            .setView(input)
            .setPositiveButton("حفظ") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    saveSelectedServer(
                        config = text,
                        name = "إعداد يدوي مخصص",
                        flag = "🛠️",
                        badge = "MANUAL",
                        pingText = "تم الإدخال يدوياً"
                    )
                    showToast("تم حفظ الإعدادات.")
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
        binding.tvSelectedFlag.text = prefs.getString("srv_flag", "🌐")
        binding.tvSelectedName.text = prefs.getString("srv_name", "اضغط لاختيار السيرفر")
        binding.tvSelectedBadge.text = prefs.getString("srv_badge", "AUTO")
        binding.tvSelectedPing.text = prefs.getString("srv_ping", "مجاني و VIP من السحابة")
    }

    private fun requestPermissionAndConnect() {
        val rawConfig = prefs.getString("wg_config", "").orEmpty().trim()
        if (rawConfig.isEmpty() || !rawConfig.contains("[Interface]", ignoreCase = true)) {
            showToast("اختر سيرفراً جاهزاً أو استورد ملف .conf من ⚙️ أولاً.")
            openServerPicker()
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) vpnPermissionLauncher.launch(prepareIntent) else startTunnel()
    }

    private fun startTunnel() {
        val rawConfig = prefs.getString("wg_config", "").orEmpty().trim()
        isBusy = true
        binding.tvStatus.text = "جاري الاتصال..."
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.status_connecting))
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
            statsJob?.cancel()
            statsJob = null
            binding.tvStatus.text = "غير متصل"
            binding.tvStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.tvConnectLabel.text = "اتصال"
            binding.tvTimer.text = "00:00:00"
            binding.tvRx.text = "0 B"
            binding.tvTx.text = "0 B"
            setButtonTint(R.color.status_disconnected)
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
                binding.tvTimer.text = String.format(Locale.US, "%02d:%02d:%02d", h, m, s)

                val stats = withContext(Dispatchers.IO) { VpnManager.getStatistics(this@MainActivity) }
                binding.tvRx.text = formatBytes(stats?.totalRx() ?: 0L)
                binding.tvTx.text = formatBytes(stats?.totalTx() ?: 0L)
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

    private fun setButtonTint(colorRes: Int) {
        ViewCompat.setBackgroundTintList(
            binding.btnConnect,
            ContextCompat.getColorStateList(this, colorRes)
        )
    }

    private fun showToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
