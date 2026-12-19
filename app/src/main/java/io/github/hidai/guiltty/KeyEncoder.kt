package io.github.hidai.guiltty

import android.view.KeyCharacterMap
import android.view.KeyEvent

/** Turns key events into the byte sequences that xterm sends. */
object KeyEncoder {
    private const val ESC = "\u001b"
    const val BACKSPACE = "\u007f"
    const val DELETE = "$ESC[3~"

    /** Returns null when the key should be left to the system (for example IME keys). */
    fun encode(event: KeyEvent, appCursor: Boolean): ByteArray? = encodeString(event, appCursor)?.toByteArray()

    /**
     * A key sent as `CSI 1;mod c` with modifiers, else as `SS3 c` ([ss3]) or `CSI c`.
     * [mod] is the xterm modifier parameter: 1 + Shift(1) + Alt(2) + Ctrl(4).
     */
    fun cursorKey(c: Char, ss3: Boolean, mod: Int = 1): String = when {
        mod > 1 -> "$ESC[1;$mod$c"
        ss3 -> "${ESC}O$c"
        else -> "$ESC[$c"
    }

    private fun encodeString(e: KeyEvent, appCursor: Boolean): String? {
        val shift = e.isShiftPressed
        val alt = e.isAltPressed
        val ctrl = e.isCtrlPressed
        val mod = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)

        fun cursorKey(c: Char): String = cursorKey(c, appCursor, mod)
        fun tildeKey(n: Int): String = if (mod > 1) "$ESC[$n;$mod~" else "$ESC[$n~"
        fun ss3Key(c: Char): String = cursorKey(c, true, mod)
        fun altPrefix(s: String): String = if (alt) ESC + s else s

        return when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> cursorKey('A')
            KeyEvent.KEYCODE_DPAD_DOWN -> cursorKey('B')
            KeyEvent.KEYCODE_DPAD_RIGHT -> cursorKey('C')
            KeyEvent.KEYCODE_DPAD_LEFT -> cursorKey('D')
            KeyEvent.KEYCODE_MOVE_HOME -> cursorKey('H')
            KeyEvent.KEYCODE_MOVE_END -> cursorKey('F')
            KeyEvent.KEYCODE_INSERT -> tildeKey(2)
            KeyEvent.KEYCODE_FORWARD_DEL -> tildeKey(3)
            KeyEvent.KEYCODE_PAGE_UP -> tildeKey(5)
            KeyEvent.KEYCODE_PAGE_DOWN -> tildeKey(6)
            KeyEvent.KEYCODE_F1 -> ss3Key('P')
            KeyEvent.KEYCODE_F2 -> ss3Key('Q')
            KeyEvent.KEYCODE_F3 -> ss3Key('R')
            KeyEvent.KEYCODE_F4 -> ss3Key('S')
            KeyEvent.KEYCODE_F5 -> tildeKey(15)
            KeyEvent.KEYCODE_F6 -> tildeKey(17)
            KeyEvent.KEYCODE_F7 -> tildeKey(18)
            KeyEvent.KEYCODE_F8 -> tildeKey(19)
            KeyEvent.KEYCODE_F9 -> tildeKey(20)
            KeyEvent.KEYCODE_F10 -> tildeKey(21)
            KeyEvent.KEYCODE_F11 -> tildeKey(23)
            KeyEvent.KEYCODE_F12 -> tildeKey(24)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> altPrefix("\r")
            KeyEvent.KEYCODE_TAB -> if (shift) "$ESC[Z" else altPrefix("\t")
            KeyEvent.KEYCODE_DEL -> altPrefix(if (ctrl) "\u0008" else BACKSPACE)
            KeyEvent.KEYCODE_ESCAPE -> ESC

            // Keys for the IME: never send them to the remote side.
            KeyEvent.KEYCODE_ZENKAKU_HANKAKU,
            KeyEvent.KEYCODE_HENKAN,
            KeyEvent.KEYCODE_MUHENKAN,
            KeyEvent.KEYCODE_KATAKANA_HIRAGANA,
            KeyEvent.KEYCODE_EISU,
            KeyEvent.KEYCODE_KANA,
            KeyEvent.KEYCODE_LANGUAGE_SWITCH -> null

            else -> printable(e, ctrl)?.let(::altPrefix)
        }
    }

    private fun printable(e: KeyEvent, ctrl: Boolean): String? {
        val meta = e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv()
        val cp = e.getUnicodeChar(meta)
        // TODO(M1): support dead keys.
        if (cp == 0 || cp and KeyCharacterMap.COMBINING_ACCENT != 0) return null

        return if (ctrl) controlChar(cp) else String(Character.toChars(cp))
    }

    /** Ctrl+key, same as xterm. */
    private fun controlChar(cp: Int): String? {
        val c = when (cp) {
            in 'a'.code..'z'.code -> cp - 'a'.code + 1
            in '@'.code..'_'.code -> cp - '@'.code
            ' '.code, '2'.code -> 0
            '3'.code -> 0x1b
            '4'.code -> 0x1c
            '5'.code -> 0x1d
            '6'.code -> 0x1e
            '7'.code, '/'.code -> 0x1f
            '8'.code, '?'.code -> 0x7f
            else -> return null
        }
        return c.toChar().toString()
    }
}
