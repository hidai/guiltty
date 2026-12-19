package io.github.hidai.guiltty

/** JNI bindings to the Rust core (core/src/jni_api.rs). Use through [Session]. */
object Native {
    init {
        System.loadLibrary("guilttycore")
    }

    // Must match EVENT_* in core/src/session.rs.
    const val EVENT_DIRTY = 1
    const val EVENT_TITLE = 1 shl 1
    const val EVENT_CLOSED = 1 shl 2
    const val EVENT_CLIPBOARD = 1 shl 3
    const val EVENT_AUTH = 1 shl 4

    external fun connect(
        host: String,
        port: Int,
        user: String,
        knownHostsPath: String,
        privateKey: ByteArray?,
        command: String,
        cols: Int,
        rows: Int,
    ): Long
    external fun generateKey(comment: String): ByteArray
    external fun publicKey(privateKey: ByteArray): String

    /** For example "ED25519 SHA256:abc...", for a public key line. */
    external fun fingerprint(publicKey: String): String
    external fun write(h: Long, data: ByteArray)
    external fun resize(h: Long, cols: Int, rows: Int, cellW: Int, cellH: Int)
    external fun scroll(h: Long, delta: Int)
    external fun selectStart(h: Long, col: Int, row: Int, right: Boolean, kind: Int)
    external fun selectUpdate(h: Long, col: Int, row: Int, right: Boolean)
    external fun selectClear(h: Long)
    external fun selectionText(h: Long): String

    /**
     * The URI of the link at a cell, or "". [out] (5 ints) gets the start col, start row,
     * end col, end row and 1 for an OSC 8 hyperlink.
     */
    external fun linkAt(h: Long, col: Int, row: Int, out: IntArray): String
    external fun snapshot(h: Long, out: IntArray): Int
    external fun waitEvents(h: Long, timeoutMs: Int): Int
    external fun title(h: Long): String
    external fun takeClipboard(h: Long): String
    /** 0 before login, else an [AuthMethod] value. */
    external fun authMethod(h: Long): Int
    external fun destroy(h: Long)

    /** Starts logging and installs the panic report hook. */
    external fun init(crashLogPath: String)
}
