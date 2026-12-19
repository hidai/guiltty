package io.github.hidai.guiltty

import android.util.AtomicFile
import java.io.File

/** Writes [file] so that a crash or power loss never leaves it half written. */
fun writeAtomically(file: File, bytes: ByteArray) {
    val atomic = AtomicFile(file)
    val out = atomic.startWrite()
    try {
        out.write(bytes)
        atomic.finishWrite(out)
    } catch (e: Exception) {
        atomic.failWrite(out)
        throw e
    }
}
