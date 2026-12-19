package io.github.hidai.guiltty

import java.io.File

/**
 * Removes the saved keys of [host]:[port] from the OpenSSH `known_hosts` [file], whose
 * lines are written by the Rust core. Returns true if any key was removed.
 */
fun forgetHostKey(file: File, host: String, port: Int): Boolean {
    if (!file.exists()) return false
    val name = if (port == Host.DEFAULT_PORT) host else "[$host]:$port"
    val lines = file.readLines()
    val kept = lines.filter { line ->
        val hosts = line.trim().substringBefore(' ')
        line.startsWith("#") || name !in hosts.split(',')
    }
    if (kept.size == lines.size) return false
    writeAtomically(file, kept.joinToString("") { "$it\n" }.toByteArray())
    return true
}
