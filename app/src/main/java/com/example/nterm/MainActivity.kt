package com.example.nterm

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import kotlin.math.max

/** One window with one session. More windows are more instances of this activity. */
class MainActivity : Activity() {

    private lateinit var view: TerminalView
    private lateinit var header: HeaderBar
    private lateinit var panel: HostsPanel
    private lateinit var settingsPanel: SettingsPanel
    private lateinit var scrim: View

    private val app get() = application as App

    private var session: Session? = null
    private var current: Host? = null

    /** Runs after any window, this one too, changed the hosts. */
    private val onHostsChanged: () -> Unit = {
        current = current?.let { app.store.get(it.id) ?: it }
        updateHeader()
        if (openPanelView === panel) panel.update(app.store.hosts)
    }

    /** Runs after any window, this one too, changed the settings. */
    private val onSettingsChanged: () -> Unit = {
        val settings = app.settings.current
        view.defaultFontSp = settings.fontSize
        view.lineSpacing = settings.lineSpacing
        view.copyOnSelect = settings.copyOnSelect
        settingsPanel.update(settings)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The header is light, so the system draws dark caption buttons and status bar icons.
        // From API 35, our header is drawn inside the caption bar; the system keeps its own buttons on top.
        val appearance = WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            if (Build.VERSION.SDK_INT >= 35) WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND else 0
        // Touch decorView first: on API 33, insetsController throws if the decor view does not exist yet.
        window.decorView.setBackgroundColor(UiColors.BACKGROUND)
        window.insetsController?.setSystemBarsAppearance(appearance, appearance)
        // Edge to edge on every API level, as API 35 does by itself. Without this, on API 33 the
        // decor view takes the insets, applyInsets() never runs, and the panels cover the header.
        // Deprecated from API 35 only because it is always false there.
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)

        view = TerminalView(this)
        val mono = view.regularTypeface
        header = HeaderBar(this, mono)
        panel = HostsPanel(this, mono)
        settingsPanel = SettingsPanel(this, mono)
        scrim = View(this)

        view.onHostsRequest = { openPanel() }
        view.onReconnectRequest = { current?.let { connect(it) } ?: openPanel() }
        view.onNewWindowRequest = { openNewWindow() }
        view.onSettingsRequest = { openSettings() }
        header.onHostButton = { if (openPanelView != null) closePanel() else openPanel() }
        panel.actions = panelActions
        settingsPanel.actions = settingsActions
        scrim.setOnClickListener { closePanel() }
        panels.forEach { it.visibility = View.GONE }
        scrim.visibility = View.GONE

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(HEADER_HEIGHT_DP)))
            addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val root = FrameLayout(this).apply {
            addView(column)
            addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            for (p in panels) {
                addView(p, FrameLayout.LayoutParams(dp(PANEL_WIDTH_DP), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
            }
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            applyInsets(v, insets)
            WindowInsets.CONSUMED
        }
        setContentView(root)

        app.windows++
        app.store.addListener(onHostsChanged)
        app.settings.addListener(onSettingsChanged)
        onSettingsChanged()
        val start = startHost(savedInstanceState)
        if (start != null) connect(start) else view.post { openPanel() }
        CrashLog.take(this)?.let { showCrashReport(it) }
    }

    /**
     * After Android recreated this window: the host it was connected to. In the only window:
     * the last used host. In another window: none, so the user picks one.
     */
    private fun startHost(state: Bundle?): Host? {
        if (state != null) return state.getString(STATE_HOST_ID)?.let { app.store.get(it) }
        return if (app.windows == 1) app.store.last() else null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_HOST_ID, current?.id)
    }

    private fun openNewWindow() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
        )
    }

    /** Shown once after an internal error, so the user can send the details. */
    private fun showCrashReport(report: String) {
        AlertDialog.Builder(this)
            .setTitle("nterm had an internal error last time")
            .setMessage("You can copy the details and send them to the developer.\n\n" + report.take(600))
            .setPositiveButton("Copy details") { _, _ -> view.copyToClipboard(report, "Details copied") }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onDestroy() {
        app.store.removeListener(onHostsChanged)
        app.settings.removeListener(onSettingsChanged)
        app.windows--
        session?.release()
        super.onDestroy()
    }

    /**
     * In desktop windowing the header goes into the caption bar, between the system
     * elements. Without a caption bar (full screen) the header gets its own row.
     */
    private fun applyInsets(root: View, insets: WindowInsets) {
        val caption = insets.getInsets(WindowInsets.Type.captionBar())
        val bars = insets.getInsets(WindowInsets.Type.systemBars())
        val ime = insets.getInsets(WindowInsets.Type.ime())
        val statusTop = insets.getInsets(WindowInsets.Type.statusBars()).top

        val inCaption = caption.top > 0
        val bottom = max(bars.bottom, ime.bottom)

        var reservedLeft = 0
        var reservedRight = 0
        if (Build.VERSION.SDK_INT >= 35 && inCaption) {
            for (r in insets.getBoundingRects(WindowInsets.Type.captionBar())) {
                if (r.centerX() < root.width / 2) reservedLeft = max(reservedLeft, r.right)
                else reservedRight = max(reservedRight, root.width - r.left)
            }
        }
        val headerTop = if (inCaption) 0 else statusTop
        val headerHeight = if (inCaption) caption.top else statusTop + dp(HEADER_HEIGHT_DP)
        header.layoutParams = header.layoutParams.apply { height = headerHeight }
        header.setReserved(bars.left + reservedLeft, bars.right + reservedRight, headerTop)
        view.setPadding(bars.left, 0, bars.right, bottom)

        val margin = dp(8)
        for (p in panels) {
            p.layoutParams = (p.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = headerHeight
                marginStart = bars.left + reservedLeft + margin
                bottomMargin = bottom + margin
                width = if (root.width > 0) minOf(dp(PANEL_WIDTH_DP), max(0, root.width - marginStart - margin)) else dp(PANEL_WIDTH_DP)
            }
        }
    }

    // ---- Panels --------------------------------------------------------------------------

    private val panels by lazy { listOf<View>(panel, settingsPanel) }

    /** The open panel, hosts or settings. Only one is open at a time. */
    private val openPanelView: View? get() = panels.find { it.visibility == View.VISIBLE }

    /** Registered only while a panel is open, so that Back closes the panel and not the window. */
    private val closePanelOnBack = OnBackInvokedCallback { closePanel() }

    private fun showPanel(p: View) {
        val previous = openPanelView
        previous?.visibility = View.GONE
        p.visibility = View.VISIBLE
        scrim.visibility = View.VISIBLE
        if (previous == null) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, closePanelOnBack)
        }
    }

    private fun openPanel() {
        showPanel(panel)
        panel.show(app.store.hosts, app.appKey.fingerprint())
    }

    private fun openSettings() {
        showPanel(settingsPanel)
        settingsPanel.requestFocus()
    }

    private fun closePanel() {
        val p = openPanelView ?: return
        p.visibility = View.GONE
        scrim.visibility = View.GONE
        onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closePanelOnBack)
        view.requestFocus()
    }

    private val settingsActions = object : SettingsPanel.Actions {
        override fun change(settings: Settings) = app.settings.save(settings)
        override fun close() = closePanel()
    }

    private val panelActions = object : HostsPanel.Actions {
        // Not just connect(): inside this object that would call this method again.
        override fun connect(host: Host) = this@MainActivity.connect(host)

        override fun edit(host: Host) = showEditDialog(host)

        override fun forgetHostKey(host: Host) = confirm(
            "Forget host key",
            "Remove the saved host key of ${host.host}? At the next connection " +
                "you will be asked to check the key again.",
            "Forget",
        ) {
            val removed = forgetHostKey(app.knownHostsFile, host.host, host.port)
            view.showNotice(if (removed) "Host key removed" else "No saved host key")
        }

        override fun delete(host: Host) =
            confirm("Delete host", "Delete ${host.name} (${host.address}) from the list?", "Delete") {
                app.store.delete(host.id)
            }

        override fun copyPublicKey() {
            runCatching { app.appKey.publicKey() }
                .onSuccess { view.copyToClipboard(it, "Public key copied") }
                .onFailure { view.showNotice("The key cannot be read") }
        }

        override fun openSettings() = this@MainActivity.openSettings()

        override fun close() = closePanel()
    }

    private fun confirm(title: String, message: String, button: String, onConfirm: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(button) { _, _ -> onConfirm() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showEditDialog(host: Host) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        fun field(label: String, value: String, type: Int, hint: String = "") = EditText(this).apply {
            setText(value)
            this.hint = hint
            isSingleLine = true
            inputType = type
            form.addView(TextView(this@MainActivity).apply { text = label })
            form.addView(this)
        }
        fun EditText.value() = text.toString().trim()

        val name = field("Name", host.name, InputType.TYPE_CLASS_TEXT)
        val address = field("Host", host.host, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val port = field("Port", host.port.toString(), InputType.TYPE_CLASS_NUMBER)
        val user = field("User", host.user, InputType.TYPE_CLASS_TEXT)
        val command = field(
            "Run after login (optional)", host.command, InputType.TYPE_CLASS_TEXT,
            hint = "for example: tmux new -A -s main",
        )
        AlertDialog.Builder(this)
            .setTitle("Edit host")
            .setView(form)
            .setPositiveButton("Save") { _, _ ->
                val hostText = address.value()
                val updated = host.copy(
                    name = name.value().ifEmpty { hostText },
                    host = hostText,
                    port = port.value().toIntOrNull()?.takeIf { it in Host.PORTS } ?: host.port,
                    user = user.value(),
                    command = command.value(),
                )
                if (updated.host.isNotEmpty() && updated.user.isNotEmpty()) app.store.save(updated)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- Session -------------------------------------------------------------------------

    /** Password and host key questions are asked inside the terminal, like the ssh command. */
    private fun connect(host: Host) {
        closePanel()
        session?.release()
        val saved = app.store.markUsed(host)
        current = saved

        val (cols, rows) = view.gridSize()
        val key = app.appKey.privateKey()
        val s = try {
            Session(
                saved.host, saved.port, saved.user, app.knownHostsFile.path, key, saved.command,
                cols, rows, Listener(saved.id),
            )
        } finally {
            key?.fill(0)
        }
        session = s
        view.session = s
        updateHeader()
        title = saved.name
        view.requestFocus()
    }

    /** Events of the current session. [Session] drops the events of a released one. */
    private inner class Listener(private val hostId: String) : Session.Listener {
        override fun onDirty() {
            view.postInvalidateOnAnimation()
        }

        override fun onTitle(title: String) {
            this@MainActivity.title = title.ifEmpty { current?.name }
        }

        override fun onClipboard(text: String) {
            view.copyToClipboard(text)
        }

        override fun onAuthenticated(method: AuthMethod) {
            val auth = when (method) {
                AuthMethod.KEY -> "key"
                AuthMethod.PASSWORD, AuthMethod.KEYBOARD_INTERACTIVE -> "password"
                AuthMethod.NONE -> return
            }
            app.store.setLastAuth(hostId, auth)
        }

        override fun onClosed() {
            updateHeader()
            view.invalidate()
        }
    }

    private fun updateHeader() {
        header.show(current, session?.isClosed == true)
    }

    companion object {
        private const val PANEL_WIDTH_DP = 560
        private const val HEADER_HEIGHT_DP = 36
        private const val STATE_HOST_ID = "hostId"
    }
}
