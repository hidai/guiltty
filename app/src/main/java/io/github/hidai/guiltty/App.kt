package io.github.hidai.guiltty

import android.app.Application
import java.io.File

/**
 * State shared by all windows. Each window is a [MainActivity] with its own session, and
 * all of them run on the same main thread, so this needs no locks.
 */
class App : Application() {
    val store by lazy { HostStore(this) }
    val settings by lazy { SettingsStore(this) }
    val appKey by lazy { AppKey(this) }
    val knownHostsFile by lazy { File(filesDir, "known_hosts") }
    val typefaces by lazy { TerminalFont.load(this) }

    /** Open windows. The first one connects to the last used host. */
    var windows = 0

    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        importOldSettings()
    }

    /** The connect dialog of earlier builds saved one host in the preferences of MainActivity. */
    private fun importOldSettings() {
        val prefs = getSharedPreferences("MainActivity", MODE_PRIVATE)
        if (!prefs.contains("host")) return
        val host = prefs.getString("host", "").orEmpty()
        val user = prefs.getString("user", "").orEmpty()
        if (store.hosts.isEmpty() && host.isNotEmpty() && user.isNotEmpty()) {
            store.save(Host(name = host, host = host, port = prefs.getInt("port", Host.DEFAULT_PORT), user = user, lastUsed = 1))
        }
        prefs.edit().clear().apply()
    }
}
