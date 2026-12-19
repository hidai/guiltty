package io.github.hidai.guiltty

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** A saved connection. */
data class Host(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = DEFAULT_PORT,
    val user: String,
    /** Run instead of the login shell, for example `tmux new -A -s main`. Empty: shell. */
    val command: String = "",
    /** How the last login worked: "key", "password" or null if never logged in. */
    val lastAuth: String? = null,
    val lastUsed: Long = 0,
) {
    val address: String get() = if (port == DEFAULT_PORT) "$user@$host" else "$user@$host:$port"

    companion object {
        const val DEFAULT_PORT = 22
        val PORTS = 1..65535

        /** Parses `user@host` or `user@host:port`. Returns null if it is not in that form. */
        fun parse(text: String): Host? {
            val m = Regex("""^\s*([^@\s]+)@([^@\s:\[\]]+|\[[0-9a-fA-F:.]+\])(?::(\d{1,5}))?\s*$""").matchEntire(text)
                ?: return null
            val (user, rawHost, rawPort) = m.destructured
            val port = if (rawPort.isEmpty()) DEFAULT_PORT else rawPort.toInt()
            if (port !in PORTS) return null
            val host = rawHost.removePrefix("[").removeSuffix("]")
            return Host(name = host, host = host, port = port, user = user)
        }
    }
}

/**
 * Saved connections, in `hosts.json` in app storage. Not meant to be edited by hand.
 * One instance is shared by all windows (see [App]); use it on the main thread only.
 */
class HostStore(context: Context) {
    private val file = File(context.filesDir, "hosts.json")

    /** Most recently used first. */
    var hosts: List<Host> = load()
        private set

    /** Called after every change, so that all windows show the same hosts. */
    private val listeners = mutableListOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    fun last(): Host? = hosts.firstOrNull()?.takeIf { it.lastUsed > 0 }

    fun get(id: String): Host? = hosts.find { it.id == id }

    /** Adds [host], or replaces the saved host with the same id. */
    fun save(host: Host) {
        hosts = (hosts.filter { it.id != host.id } + host).sortedByDescending { it.lastUsed }
        write()
    }

    fun delete(id: String) {
        hosts = hosts.filter { it.id != id }
        write()
    }

    /** The saved host with the same user, host and port as [host]. */
    private fun findSame(host: Host): Host? =
        hosts.find { it.user == host.user && it.host == host.host && it.port == host.port }

    /**
     * Saves [host] as used now. The saved host with the same id, or else with the same
     * address, is used if there is one; else [host] is added. Returns the saved host.
     */
    fun markUsed(host: Host): Host {
        val saved = get(host.id) ?: findSame(host) ?: host
        return saved.copy(lastUsed = System.currentTimeMillis()).also { save(it) }
    }

    fun setLastAuth(id: String, auth: String) {
        get(id)?.let { if (it.lastAuth != auth) save(it.copy(lastAuth = auth)) }
    }

    private fun load(): List<Host> {
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONObject(file.readText()).getJSONArray("hosts")
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                Host(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    host = o.getString("host"),
                    port = o.optInt("port", Host.DEFAULT_PORT),
                    user = o.getString("user"),
                    command = o.optString("command"),
                    lastAuth = o.optString("lastAuth").ifEmpty { null },
                    lastUsed = o.optLong("lastUsed"),
                )
            }.sortedByDescending { it.lastUsed }
        } catch (e: Exception) {
            android.util.Log.w("HostStore", "cannot read $file", e)
            emptyList()
        }
    }

    private fun write() {
        val array = JSONArray()
        for (h in hosts) {
            array.put(
                JSONObject()
                    .put("id", h.id)
                    .put("name", h.name)
                    .put("host", h.host)
                    .put("port", h.port)
                    .put("user", h.user)
                    .put("command", h.command)
                    .put("lastAuth", h.lastAuth ?: "")
                    .put("lastUsed", h.lastUsed),
            )
        }
        writeAtomically(file, JSONObject().put("version", 1).put("hosts", array).toString(2).toByteArray())
        listeners.toList().forEach { it() }
    }
}
