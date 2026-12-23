package com.shieldvpn.app

data class VpnServer(
    val id: String,
    val name: String,
    val country: String,
    val flag: String,
    val type: String,
    val pingHost: String,
    val config: String,
    var pingMs: Int = -1
) {
    val isVip: Boolean get() = type.equals("vip", ignoreCase = true)
}
