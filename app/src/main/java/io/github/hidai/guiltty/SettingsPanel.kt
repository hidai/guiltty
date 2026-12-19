package io.github.hidai.guiltty

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/**
 * The settings panel, from "Settings…" in the "⋮" menu or the context menu. It drops down
 * from "⋮". Changes are saved and shown in all windows at once, so there is no "Save" button.
 * Below the settings: this device's SSH key and the app version.
 * Keys: + / - / 0 change the font size, Esc closes.
 */
class SettingsPanel(context: Context, private val monospace: Typeface, private val ui: UiColors) : LinearLayout(context) {

    interface Actions {
        fun change(settings: Settings)
        fun copyPublicKey()
        fun close()
    }

    var actions: Actions? = null

    private var settings = Settings()

    private val fontSize: TextView
    private val lineSpacing: TextView
    private val copyOnSelect: Button
    private val keyFingerprint = context.label("", ui.onSurfaceVariant, 12f, monospace)

    init {
        panelStyle(ui)
        // The panel takes the keys itself, so they work before Tab moves to a button.
        isFocusable = true
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false

        addView(context.label("Settings", ui.onSurface, 16f, MEDIUM))

        fontSize = addStepperRow(
            "Font size",
            smaller = { setFontSize(settings.fontSize - 1) },
            larger = { setFontSize(settings.fontSize + 1) },
            reset = { setFontSize(Settings.DEFAULT_FONT_SIZE) },
        )
        addView(context.label(
            "Ctrl+= and Ctrl+- change the size in one window only. Ctrl+0 goes back to this size.",
            ui.onSurfaceVariant, 12f,
        ))
        lineSpacing = addStepperRow(
            "Line spacing",
            smaller = { setLineSpacing(settings.lineSpacing - Settings.LINE_SPACING_STEP) },
            larger = { setLineSpacing(settings.lineSpacing + Settings.LINE_SPACING_STEP) },
            reset = { setLineSpacing(Settings.DEFAULT_LINE_SPACING) },
        )
        copyOnSelect = addToggleRow("Copy on select") {
            actions?.change(settings.copy(copyOnSelect = !settings.copyOnSelect))
        }
        addView(context.label(
            "Text selected with the mouse goes to the clipboard at once.",
            ui.onSurfaceVariant, 12f,
        ))

        addView(View(context).apply { setBackgroundColor(ui.outlineVariant) }, below(14, height = context.dp(1)))
        val key = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(context.label("SSH key for this device", ui.onSurface, 14f))
            addView(keyFingerprint)
            addView(context.label(
                "Add it to ~/.ssh/authorized_keys on a server to log in without a password. " +
                    "Hosts that do not have it ask for a password.",
                ui.onSurfaceVariant, 12f,
            ))
        }
        addView(withButton(key, button("Copy public key") { actions?.copyPublicKey() }), below(10))
        addView(context.label("guiltty ${context.appVersion()}", ui.onSurfaceVariant, 10f).apply { gravity = Gravity.END }, below(10))
    }

    /** Shows the fingerprint of this device's key, which is read when the panel opens. */
    fun showKey(fingerprint: String) {
        keyFingerprint.text = fingerprint
    }

    /** Adds a row with [name] and an On / Off button. Returns the button. */
    private fun addToggleRow(name: String, toggle: () -> Unit): Button {
        val onOff = button("", toggle)
        addRow(name) { addView(onOff, LayoutParams(context.dp(72), LayoutParams.WRAP_CONTENT)) }
        return onOff
    }

    /** Adds a row with [name], a value and the buttons smaller, larger and Reset. Returns the value view. */
    private fun addStepperRow(
        name: String,
        smaller: () -> Unit,
        larger: () -> Unit,
        reset: () -> Unit,
    ): TextView {
        val what = name.lowercase()
        val value = context.label("", ui.onSurface, 14f, monospace).apply {
            gravity = Gravity.CENTER
        }
        // Buttons are never disabled: a disabled button loses focus to the terminal behind.
        addRow(name) {
            addView(button("\u2212", smaller).apply { contentDescription = "Smaller $what" })
            addView(value, LayoutParams(context.dp(56), LayoutParams.WRAP_CONTENT))
            addView(button("+", larger).apply { contentDescription = "Larger $what" })
            addView(button("Reset", reset), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(8)
            })
        }
        return value
    }

    /** Adds a row with [name] on the left and the views that [controls] adds on the right. */
    private fun addRow(name: String, controls: LinearLayout.() -> Unit) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(context.label(name, ui.onSurface, 14f), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            controls()
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(10)
        })
    }

    /** Shows [settings] changed here or in another window. */
    fun update(settings: Settings) {
        this.settings = settings
        fontSize.text = settings.fontSize.toString()
        lineSpacing.text = String.format(Locale.ROOT, "%.2f", settings.lineSpacing / 100f)
        copyOnSelect.text = if (settings.copyOnSelect) "On" else "Off"
        // On is filled, like the main action of a panel; Off is tonal.
        copyOnSelect.setButtonColors(ui, if (settings.copyOnSelect) ButtonStyle.FILLED else ButtonStyle.TONAL)
        copyOnSelect.contentDescription = "Copy on select: ${copyOnSelect.text}"
    }

    private fun setFontSize(size: Int) {
        actions?.change(settings.copy(fontSize = size.coerceIn(Settings.FONT_SIZES)))
    }

    private fun setLineSpacing(percent: Int) {
        actions?.change(settings.copy(lineSpacing = percent.coerceIn(Settings.LINE_SPACINGS)))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                actions?.close()
                return true
            }
            Settings.fontSizeForKey(event.keyCode, settings.fontSize, Settings.DEFAULT_FONT_SIZE)?.let {
                setFontSize(it)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun button(text: String, onClick: () -> Unit) = context.button(text, ui, onClick = onClick).apply {
        minWidth = context.dp(48)
        minimumWidth = context.dp(48)
    }
}
