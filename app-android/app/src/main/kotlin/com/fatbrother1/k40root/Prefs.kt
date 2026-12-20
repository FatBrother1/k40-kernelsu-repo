package com.fatbrother1.k40root

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class Prefs(context: Context) {
    private val sp = context.applicationContext
        .getSharedPreferences("k40root", Context.MODE_PRIVATE)

    var hostIp by mutableStateOf(sp.getString("host_ip", "") ?: "")
        private set
    var port by mutableStateOf(sp.getString("port", "") ?: "")
        private set
    var themeMode by mutableIntStateOf(sp.getInt("theme_mode", 0))
        private set

    fun updateHostIp(value: String) {
        hostIp = value.trim()
        sp.edit().putString("host_ip", hostIp).apply()
    }

    fun updatePort(value: String) {
        port = value.trim().filter { it.isDigit() }
        sp.edit().putString("port", port).apply()
    }

    fun updateThemeMode(value: Int) {
        themeMode = value
        sp.edit().putInt("theme_mode", value).apply()
    }

    val endpoint: String
        get() = if (hostIp.isNotBlank() && port.isNotBlank()) "$hostIp:$port" else ""
}
