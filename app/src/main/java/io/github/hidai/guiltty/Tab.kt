package io.github.hidai.guiltty

/**
 * One tab of a window: one connection to one host, for the whole life of the tab.
 * [host] changes only when the saved host is edited, never to another host.
 */
class Tab(var host: Host) {
    var session: Session? = null

    /** The title the remote program set (OSC 0 / 2), or empty. */
    var title = ""

    val label: String get() = title.ifEmpty { host.name }

    val isClosed: Boolean get() = session?.isClosed == true

    fun release() {
        session?.release()
        session = null
    }
}
