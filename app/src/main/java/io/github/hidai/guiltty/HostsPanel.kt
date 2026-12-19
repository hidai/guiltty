package io.github.hidai.guiltty

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The hosts panel: the saved hosts with a menu each, and below them a field to connect to a
 * new `user@host`. It drops down from "+" in the header, and the chosen host opens in a new
 * tab. It is only about where to connect: this device's key and the settings are in the "⋮"
 * menu.
 * Keys: Up / Down to choose a host, Enter to open it, Down from the last host goes to the
 * field and Up from the field comes back, Esc closes.
 */
class HostsPanel(context: Context, private val monospace: Typeface, private val ui: UiColors) : LinearLayout(context) {

    interface Actions {
        /** Opens [host] in a new tab. */
        fun open(host: Host)
        fun edit(host: Host)
        fun forgetHostKey(host: Host)
        fun delete(host: Host)
        fun close()
    }

    var actions: Actions? = null

    private var hosts: List<Host> = emptyList()
    private var selected = 0

    private val rows = LinearLayout(context).apply { orientation = VERTICAL }
    // The first start: tell where the key is, so the first login can use it.
    private val empty = context.label(
        "No saved hosts yet. Type user@host below and press Enter.\n\n" +
            "To log in with a key, first add this device's public key to ~/.ssh/authorized_keys " +
            "on the server: \u22EE (top right) \u2192 Copy public key.",
        ui.onSurfaceVariant, 13f,
    ).apply {
        isSingleLine = false
        ellipsize = null
    }

    // A Material 3 outlined text field: a thin outline, a thicker one in the primary color
    // while it has focus.
    private val input = EditText(context).apply {
        hint = "user@host:port"
        setHintTextColor(ui.onSurfaceVariant)
        setTextColor(ui.onSurface)
        typeface = monospace
        textSize = 14f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setPadding(context.dp(16), context.dp(9), context.dp(16), context.dp(9))
    }
    private val inputError = context.label("", ui.error, 12f).apply {
        setPadding(context.dp(16), context.dp(4), context.dp(16), 0)
    }
    private fun outline(widthDp: Int, color: Int) =
        context.rounded(Color.TRANSPARENT, 4).apply { setStroke(context.dp(widthDp), color) }
    private val inputBackground =
        stateDrawable(android.R.attr.state_focused, outline(2, ui.primary), outline(1, ui.outline))
    private val inputErrorBackground = outline(2, ui.error)

    init {
        panelStyle(ui)
        // The panel takes the keys itself while no field or button has focus.
        isFocusable = true
        isFocusableInTouchMode = true
        defaultFocusHighlightEnabled = false

        addView(empty)
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(rows)
        }, below(0, weight = 1f))
        addDivider(ui, 12)
        addView(context.label("New connection", ui.onSurfaceVariant, 12f, MEDIUM), below(12))
        addView(withButton(input, context.button("Connect", ui, ButtonStyle.FILLED) { submit() }), below(6))
        addView(inputError)

        setInputError(null)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = setInputError(null)
        })
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (actionId == EditorInfo.IME_ACTION_GO || (enter && event.action == KeyEvent.ACTION_DOWN)) submit()
            actionId == EditorInfo.IME_ACTION_GO || enter
        }
        // Enter in the field connects to what is typed, not to the chosen host: hide the choice.
        input.setOnFocusChangeListener { _, _ -> highlight() }
    }

    /** Shows changed [hosts] and keeps the typed text. */
    fun update(hosts: List<Host>) {
        this.hosts = hosts
        render()
    }

    /**
     * Opens with [preferred] selected (the host of the active tab), so Enter opens one more
     * tab on it. Without saved hosts, the field has focus.
     */
    fun show(hosts: List<Host>, preferred: Host?) {
        this.hosts = hosts
        input.setText("")
        selected = hosts.indexOfFirst { it.id == preferred?.id }.coerceAtLeast(0)
        render()
        if (hosts.isEmpty()) input.requestFocus() else requestFocus()
    }

    private fun render() {
        selected = selected.coerceIn(0, (hosts.size - 1).coerceAtLeast(0))
        empty.visibility = if (hosts.isEmpty()) VISIBLE else GONE
        rows.removeAllViews()
        hosts.forEach { rows.addView(row(it)) }
        highlight()
    }

    private fun highlight() {
        val inField = input.hasFocus()
        for (i in 0 until rows.childCount) rows.getChildAt(i).isActivated = i == selected && !inField
    }

    private fun select(index: Int) {
        selected = index
        highlight()
        rows.getChildAt(index)?.scrollIntoView()
    }

    private fun submit() {
        val host = Host.parse(input.text.toString())
        if (host == null) {
            setInputError("Type user@host or user@host:port")
            return
        }
        actions?.open(host)
    }

    /** Shows [message] below the field, with the outline in the error color; null hides it. */
    private fun setInputError(message: String?) {
        // Runs on each typed character: skip when no error is shown.
        if (message == null && input.background === inputBackground) return
        inputError.text = message.orEmpty()
        inputError.visibility = if (message == null) GONE else VISIBLE
        input.background = if (message == null) inputBackground else inputErrorBackground
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            actions?.close()
            return true
        }
        val focused = findFocus()
        if (focused === input && event.keyCode == KeyEvent.KEYCODE_DPAD_UP && hosts.isNotEmpty()) {
            requestFocus()
            select(hosts.size - 1)
            return true
        }
        if (focused === this) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> select((selected - 1).coerceAtLeast(0))
                KeyEvent.KEYCODE_DPAD_DOWN ->
                    if (selected < hosts.size - 1) select(selected + 1) else input.requestFocus()
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    hosts.getOrNull(selected)?.let { actions?.open(it) }
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun row(host: Host): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(16), context.dp(6), context.dp(4), context.dp(6))
        // The chosen row (see highlight()) is activated.
        background = context.ripple(ui, 12, stateDrawable(android.R.attr.state_activated, context.rounded(ui.secondaryContainer, 12)))
        setOnClickListener { actions?.open(host) }
        setOnContextClickListener { menu(this, host); true }

        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_computer)
            imageTintList = ColorStateList.valueOf(ui.onSurfaceVariant)
        }, LayoutParams(context.dp(24), context.dp(24)).apply { marginEnd = context.dp(16) })

        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(context.label(host.name, ui.onSurface, 14f, MEDIUM))
            addView(context.label(host.address, ui.onSurfaceVariant, 12f, monospace))
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        host.lastAuth?.let { auth ->
            addView(context.label(auth, if (auth == "key") ui.primary else ui.onSurfaceVariant, 12f).apply {
                setPadding(context.dp(8), 0, context.dp(8), 0)
            })
        }
        val more = TextView(context).apply {
            text = "\u22EF"
            textSize = 18f
            setTextColor(ui.onSurfaceVariant)
            background = context.ripple(ui, PILL_DP)
            gravity = Gravity.CENTER
            contentDescription = "More for ${host.name}"
            isFocusable = true
        }
        more.setOnClickListener { menu(more, host) }
        addView(more, LayoutParams(context.dp(36), context.dp(36)))
    }

    private fun menu(anchor: View, host: Host) {
        UiMenu(context, ui)
            .add("Edit\u2026") { actions?.edit(host) }
            .add("Forget host key\u2026") { actions?.forgetHostKey(host) }
            .add("Delete\u2026") { actions?.delete(host) }
            .show(anchor)
    }
}
