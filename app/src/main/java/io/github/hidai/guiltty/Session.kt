package io.github.hidai.guiltty

import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/**
 * One SSH session. All methods must be called on the main thread.
 * Listener methods are called on the main thread too, except [Listener.onDirty].
 * After [release], the listener is not called any more.
 */
class Session(
    host: String,
    port: Int,
    user: String,
    knownHostsPath: String,
    privateKey: ByteArray?,
    command: String,
    cols: Int,
    rows: Int,
    private val listener: Listener,
) {
    interface Listener {
        /** Called on the event thread, so a redraw can be asked without a thread switch. */
        fun onDirty()
        fun onTitle(title: String)
        fun onClosed()

        /** The remote program copied [text] (OSC 52), for example tmux. */
        fun onClipboard(text: String)

        fun onAuthenticated(method: AuthMethod)
    }

    private val main = Handler(Looper.getMainLooper())

    private val handle = Native.connect(host, port, user, knownHostsPath, privateKey, command, cols, rows)

    // Set on the main thread. After this, the event thread frees the native session,
    // so the main thread must not touch `handle` any more.
    @Volatile
    private var released = false

    /** True after the remote side closed the connection. */
    @Volatile
    var isClosed = false
        private set

    init {
        thread(name = "guiltty-events", isDaemon = true) {
            while (!released) {
                val ev = Native.waitEvents(handle, 250)
                if (released) break
                if (ev and Native.EVENT_TITLE != 0) Native.title(handle).let { onMain { listener.onTitle(it) } }
                if (ev and Native.EVENT_DIRTY != 0) listener.onDirty()
                if (ev and Native.EVENT_AUTH != 0) {
                    AuthMethod.of(Native.authMethod(handle))?.let { onMain { listener.onAuthenticated(it) } }
                }
                if (ev and Native.EVENT_CLIPBOARD != 0) {
                    val text = Native.takeClipboard(handle)
                    if (text.isNotEmpty()) onMain { listener.onClipboard(text) }
                }
                if (ev and Native.EVENT_CLOSED != 0) {
                    isClosed = true
                    onMain { listener.onClosed() }
                }
            }
            Native.destroy(handle)
        }
    }

    /** Runs [block] on the main thread, unless the session was released before that. */
    private fun onMain(block: () -> Unit) {
        main.post { if (!released) block() }
    }

    fun write(data: ByteArray) {
        if (!released && !isClosed) Native.write(handle, data)
    }

    fun resize(cols: Int, rows: Int, cellW: Int, cellH: Int) {
        if (!released) Native.resize(handle, cols, rows, cellW, cellH)
    }

    fun scroll(delta: Int) {
        if (!released) Native.scroll(handle, delta)
    }

    fun selectStart(col: Int, row: Int, right: Boolean, kind: SelectionKind) {
        if (!released) Native.selectStart(handle, col, row, right, kind.ordinal)
    }

    fun selectUpdate(col: Int, row: Int, right: Boolean) {
        if (!released) Native.selectUpdate(handle, col, row, right)
    }

    fun selectClear() {
        if (!released) Native.selectClear(handle)
    }

    /** The selected text, or an empty string. */
    fun selectionText(): String = if (released) "" else Native.selectionText(handle)

    fun linkAt(col: Int, row: Int): Link? {
        if (released) return null
        val r = IntArray(5)
        val uri = Native.linkAt(handle, col, row, r)
        return if (uri.isEmpty()) null else Link(uri, r[0], r[1], r[2], r[3], r[4] != 0)
    }

    /** Returns the needed array size. [out] is filled only if it is large enough. */
    fun snapshot(out: IntArray): Int = if (released) 0 else Native.snapshot(handle, out)

    fun release() {
        released = true
    }
}

/**
 * An http(s) link on the screen. The first and last cells are in rows of the visible screen,
 * so a link that goes on above or below it has rows outside of it.
 * [explicit]: an OSC 8 hyperlink, whose text can be different from [uri].
 */
data class Link(
    val uri: String,
    val startCol: Int,
    val startRow: Int,
    val endCol: Int,
    val endRow: Int,
    val explicit: Boolean,
) {
    fun contains(col: Int, row: Int): Boolean =
        row in startRow..endRow && (row > startRow || col >= startCol) && (row < endRow || col <= endCol)
}

/** Order must match the `kind` values in core/src/jni_api.rs. */
enum class SelectionKind { SIMPLE, WORD, LINE, BLOCK }

/** How the login worked. Order must match `AuthMethod` in core/src/session.rs (values from 1). */
enum class AuthMethod {
    NONE, KEY, PASSWORD, KEYBOARD_INTERACTIVE;

    companion object {
        fun of(value: Int): AuthMethod? = entries.getOrNull(value - 1)
    }
}
