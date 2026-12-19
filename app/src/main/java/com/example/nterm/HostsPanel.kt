package com.example.nterm

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView

/**
 * The hosts panel: a field to connect to `user@host`, the saved hosts, and this device's
 * SSH key. It opens under the header button. Works with the keyboard: type to filter,
 * Up / Down to choose, Enter to connect, Esc to close.
 */
class HostsPanel(context: Context, private val monospace: Typeface) : LinearLayout(context) {

    interface Actions {
        fun connect(host: Host)
        fun edit(host: Host)
        fun forgetHostKey(host: Host)
        fun delete(host: Host)
        fun copyPublicKey()
        fun openSettings()
        fun close()
    }

    var actions: Actions? = null

    private var hosts: List<Host> = emptyList()
    private var shown: List<Host> = emptyList()
    private var selected = 0

    private val input = EditText(context).apply {
        hint = "user@host:port \u2014 new connection, or type to filter"
        setHintTextColor(UiColors.DIM)
        setTextColor(UiColors.TEXT)
        typeface = monospace
        textSize = 14f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN
        background = context.rounded(UiColors.BACKGROUND, 6)
        setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
    }

    private val rows = LinearLayout(context).apply { orientation = VERTICAL }
    private val empty = context.label("No saved hosts yet. Type user@host above and press Enter.", UiColors.DIM, 13f)
    private val keyFingerprint = context.label("", UiColors.DIM, 12f, monospace)

    init {
        panelStyle()

        addView(withButton(input, "Connect") { submit() })
        addView(empty, below(10))
        addView(ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(rows)
        }, below(8, weight = 1f))

        // This device's key: always visible, so it is clear that a key exists and is used.
        addView(View(context).apply { setBackgroundColor(UiColors.SELECTED) }, below(10, height = context.dp(1)))
        val key = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(context.label("SSH key for this device", UiColors.TEXT, 13f, Typeface.DEFAULT_BOLD))
            addView(keyFingerprint)
            addView(context.label(
                "Add it to ~/.ssh/authorized_keys on a server to log in without a password. " +
                    "Hosts that do not have it ask for a password.",
                UiColors.DIM, 12f,
            ))
        }
        addView(withButton(key, "Copy public key") { actions?.copyPublicKey() }, below(8))
        val version = context.label("nterm ${context.appVersion()}", UiColors.DIM, 10f).apply { gravity = Gravity.END }
        addView(withButton(version, "Settings\u2026") { actions?.openSettings() }, below(6))

        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                selected = 0
                render()
            }
        })
        input.setOnEditorActionListener { _, actionId, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (actionId == EditorInfo.IME_ACTION_GO || (enter && event.action == KeyEvent.ACTION_DOWN)) submit()
            actionId == EditorInfo.IME_ACTION_GO || enter
        }
        input.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> move(1)
                KeyEvent.KEYCODE_DPAD_UP -> move(-1)
                KeyEvent.KEYCODE_ESCAPE -> actions?.close()
                else -> return@setOnKeyListener false
            }
            true
        }
    }

    /** Shows changed [hosts] and keeps the typed text. */
    fun update(hosts: List<Host>) {
        this.hosts = hosts
        render()
    }

    fun show(hosts: List<Host>, fingerprint: String) {
        this.hosts = hosts
        keyFingerprint.text = fingerprint
        input.setText("") // Calls render() through the text watcher.
        input.requestFocus()
    }

    /** "user@host" is a new connection, not a filter. */
    private val isNewConnection get() = '@' in input.text

    private fun filter(): List<Host> {
        val q = input.text.toString().trim()
        if (q.isEmpty() || isNewConnection) return hosts
        return hosts.filter {
            it.name.contains(q, ignoreCase = true) || it.address.contains(q, ignoreCase = true)
        }
    }

    private fun render() {
        shown = filter()
        selected = selected.coerceIn(0, (shown.size - 1).coerceAtLeast(0))
        empty.visibility = if (hosts.isEmpty()) VISIBLE else GONE
        rows.removeAllViews()
        shown.forEach { rows.addView(row(it)) }
        highlight()
    }

    private fun highlight() {
        val typing = isNewConnection
        for (i in 0 until rows.childCount) {
            rows.getChildAt(i).background =
                context.rounded(if (i == selected && !typing) UiColors.SELECTED else UiColors.PANEL, 6)
        }
    }

    private fun move(delta: Int) {
        if (shown.isEmpty()) return
        selected = (selected + delta).coerceIn(0, shown.size - 1)
        highlight()
    }

    private fun submit() {
        if (isNewConnection) {
            val host = Host.parse(input.text.toString())
            if (host == null) {
                input.error = "Type user@host or user@host:port"
                return
            }
            actions?.connect(host)
            return
        }
        shown.getOrNull(selected)?.let { actions?.connect(it) }
    }

    private fun row(host: Host): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(10), context.dp(6), context.dp(4), context.dp(6))
        isFocusable = true
        setOnClickListener { actions?.connect(host) }
        setOnContextClickListener { menu(this, host); true }

        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(context.label(host.name, UiColors.TEXT, 14f, Typeface.DEFAULT_BOLD))
            addView(context.label(host.address, UiColors.DIM, 12f, monospace))
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        host.lastAuth?.let { auth ->
            addView(context.label(auth, if (auth == "key") UiColors.ACCENT else UiColors.DIM, 12f).apply {
                setPadding(context.dp(8), 0, context.dp(8), 0)
            })
        }
        val more = TextView(context).apply {
            text = "\u22EF"
            textSize = 18f
            setTextColor(UiColors.DIM)
            gravity = Gravity.CENTER
            contentDescription = "More for ${host.name}"
            isFocusable = true
        }
        more.setOnClickListener { menu(more, host) }
        addView(more, LayoutParams(context.dp(36), context.dp(36)))
    }

    private fun menu(anchor: View, host: Host) {
        PopupMenu(context, anchor).apply {
            menu.add("Edit\u2026").setOnMenuItemClickListener { actions?.edit(host); true }
            menu.add("Forget host key\u2026").setOnMenuItemClickListener { actions?.forgetHostKey(host); true }
            menu.add("Delete\u2026").setOnMenuItemClickListener { actions?.delete(host); true }
            show()
        }
    }

    /** A row with [main] taking the free width and a button on the right. */
    private fun withButton(main: View, text: String, onClick: () -> Unit) = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(main, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(context.button(text, onClick), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = context.dp(8) })
    }

    /** Full width, [topDp] below the view before it. */
    private fun below(topDp: Int, height: Int = LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
        LayoutParams(LayoutParams.MATCH_PARENT, height, weight).apply { topMargin = context.dp(topDp) }
}
