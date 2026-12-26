package io.github.pierrebog.lasermediaplayer.rip

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where ripped CDs go: an SFTP server, a folder on it, the MP3 bitrate. */
data class RipConfig(
    val host: String = "192.168.1.199",
    val port: Int = 22,
    val user: String = "",
    val password: String = "",
    val folder: String = "/mnt/usb-drive/Music-Tidy",
    val bitrate: String = "320k",
) {
    val ready: Boolean get() = host.isNotBlank() && user.isNotBlank() && password.isNotEmpty() &&
        folder.isNotBlank()
}

object RipSettings {

    private var prefs: SharedPreferences? = null
    private val _config = MutableStateFlow(RipConfig())
    val config: StateFlow<RipConfig> = _config.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("rip", Context.MODE_PRIVATE)
        prefs = p
        val d = RipConfig()
        _config.value = RipConfig(
            host = p.getString("host", d.host) ?: d.host,
            port = p.getInt("port", d.port),
            user = p.getString("user", d.user) ?: d.user,
            password = p.getString("password", d.password) ?: d.password,
            folder = p.getString("folder", d.folder) ?: d.folder,
            bitrate = p.getString("bitrate", d.bitrate) ?: d.bitrate,
        )
    }

    fun update(change: (RipConfig) -> RipConfig) {
        val c = change(_config.value)
        _config.value = c
        prefs?.edit {
            putString("host", c.host.trim())
            putInt("port", c.port)
            putString("user", c.user.trim())
            putString("password", c.password)
            putString("folder", c.folder.trim().trimEnd('/').ifEmpty { "/" })
            putString("bitrate", c.bitrate)
        }
    }
}
