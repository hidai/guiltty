package io.github.hidai.guiltty

import android.content.Context
import android.view.KeyEvent
import org.json.JSONObject
import java.io.File

/** App settings, shared by all windows. See docs/DESIGN.md, "Settings". */
data class Settings(
    /** Terminal font size in sp. Ctrl+= / Ctrl+- change it for one window only. */
    val fontSize: Int = DEFAULT_FONT_SIZE,
    /**
     * Row height in percent of the font's own line height. Below 100, rows are closer,
     * and tall glyphs (accents, emoji) can reach into the next row.
     */
    val lineSpacing: Int = DEFAULT_LINE_SPACING,
    /** Text selected with the mouse goes to the clipboard at once, without Ctrl+Shift+C. */
    val copyOnSelect: Boolean = false,
) {
    companion object {
        /** Same default size as the ChromeOS and Googlebook terminals. */
        const val DEFAULT_FONT_SIZE = 13
        val FONT_SIZES = 6..48

        const val DEFAULT_LINE_SPACING = 100
        val LINE_SPACINGS = 80..200
        const val LINE_SPACING_STEP = 5

        /** The font size after [keyCode]: + / = larger, - smaller, 0 [reset]. Null for other keys. */
        fun fontSizeForKey(keyCode: Int, current: Int, reset: Int): Int? = when (keyCode) {
            KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> current + 1
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> current - 1
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> reset
            else -> null
        }
    }
}

/**
 * [Settings] in `settings.json` in app storage. Unknown or bad values fall back to the
 * defaults. One instance is shared by all windows (see [App]); use it on the main thread only.
 */
class SettingsStore(context: Context) {
    private val file = File(context.filesDir, "settings.json")

    var current: Settings = load()
        private set

    /** Called after every change, so that all windows use the same settings. */
    private val listeners = mutableListOf<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    fun save(settings: Settings) {
        if (settings == current) return
        current = settings
        val json = JSONObject()
            .put("version", 1)
            .put("fontSize", settings.fontSize)
            // Saved as a multiple of the line height, as the panel shows it.
            .put("lineSpacing", settings.lineSpacing / 100.0)
            .put("copyOnSelect", settings.copyOnSelect)
        writeAtomically(file, json.toString(2).toByteArray())
        listeners.toList().forEach { it() }
    }

    private fun load(): Settings {
        if (!file.exists()) return Settings()
        return try {
            val o = JSONObject(file.readText())
            Settings(
                fontSize = o.optInt("fontSize", Settings.DEFAULT_FONT_SIZE)
                    .takeIf { it in Settings.FONT_SIZES } ?: Settings.DEFAULT_FONT_SIZE,
                lineSpacing = o.optDouble("lineSpacing")
                    .let { Math.round(it * 100 / Settings.LINE_SPACING_STEP).toInt() * Settings.LINE_SPACING_STEP }
                    .takeIf { it in Settings.LINE_SPACINGS } ?: Settings.DEFAULT_LINE_SPACING,
                copyOnSelect = o.optBoolean("copyOnSelect"),
            )
        } catch (e: Exception) {
            android.util.Log.w("SettingsStore", "cannot read $file", e)
            Settings()
        }
    }
}
