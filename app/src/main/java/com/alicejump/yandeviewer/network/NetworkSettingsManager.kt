package com.alicejump.yandeviewer.network

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ProxyMode(val id: String) {
    SYSTEM("system"),
    DIRECT("direct"),
    HTTP("http"),
    SOCKS5("socks5");

    companion object {
        fun fromId(id: String?): ProxyMode {
            return entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: SYSTEM
        }
    }
}

enum class TrafficChannel {
    API,
    MEDIA
}

data class NetworkSettings(
    val mode: ProxyMode = ProxyMode.SYSTEM,
    val host: String = "",
    val port: Int? = null,
    val directMedia: Boolean = false
) {
    val usesCustomProxy: Boolean
        get() = mode == ProxyMode.HTTP || mode == ProxyMode.SOCKS5

    fun effectiveMode(channel: TrafficChannel): ProxyMode {
        if (channel == TrafficChannel.MEDIA && directMedia) {
            return ProxyMode.DIRECT
        }
        return mode
    }

    fun normalized(): NetworkSettings {
        val trimmedHost = host.trim()
        return if (usesCustomProxy) {
            copy(host = trimmedHost)
        } else {
            copy(host = "", port = null)
        }
    }

    fun validate(): NetworkSettings {
        val clean = normalized()
        if (clean.usesCustomProxy) {
            val h = clean.host
            require(h.isNotEmpty()) { "代理主机不能为空" }
            require(
                !h.contains("://") &&
                    !h.contains("/") &&
                    !h.contains("@") &&
                    !h.any { it.isWhitespace() }
            ) { "代理主机格式无效（仅填写域名或 IP，不含协议和路径）" }
            val p = clean.port
            require(p != null && p in 1..65535) { "代理端口必须在 1 到 65535 之间" }
        }
        return clean
    }
}

object NetworkSettingsManager {
    private const val PREFS_NAME = "network_settings"
    private const val KEY_MODE = "mode"
    private const val KEY_HOST = "host"
    private const val KEY_PORT = "port"
    private const val KEY_DIRECT_MEDIA = "direct_media"

    private val _settings = MutableStateFlow(NetworkSettings())
    val settings: StateFlow<NetworkSettings> = _settings.asStateFlow()

    fun initialize(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawMode = ProxyMode.fromId(prefs.getString(KEY_MODE, ProxyMode.SYSTEM.id))
        val rawHost = prefs.getString(KEY_HOST, "") ?: ""
        val rawPort = if (prefs.contains(KEY_PORT)) prefs.getInt(KEY_PORT, -1).takeIf { it > 0 } else null
        val rawDirectMedia = prefs.getBoolean(KEY_DIRECT_MEDIA, false)

        val loaded = try {
            NetworkSettings(
                mode = rawMode,
                host = rawHost,
                port = rawPort,
                directMedia = rawDirectMedia
            ).validate()
        } catch (_: IllegalArgumentException) {
            NetworkSettings(directMedia = rawDirectMedia)
        }
        _settings.value = loaded
    }

    fun update(context: Context, newSettings: NetworkSettings): NetworkSettings {
        val validated = newSettings.validate()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit {
            putString(KEY_MODE, validated.mode.id)
            if (validated.usesCustomProxy) {
                putString(KEY_HOST, validated.host)
                putInt(KEY_PORT, validated.port!!)
            } else {
                remove(KEY_HOST)
                remove(KEY_PORT)
            }
            putBoolean(KEY_DIRECT_MEDIA, validated.directMedia)
        }
        val changed = _settings.value != validated
        _settings.value = validated
        if (changed) {
            NetworkClient.evictAllConnections()
        }
        return validated
    }

    internal fun setForTesting(newSettings: NetworkSettings) {
        _settings.value = newSettings.validate()
    }
}
