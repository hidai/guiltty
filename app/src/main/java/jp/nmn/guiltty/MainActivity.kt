package jp.nmn.guiltty

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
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

/**
 * One window with its tabs. A tab is one connection to one host for its whole life: a host
 * chosen in the hosts panel always opens in a new tab. More windows are more instances of
 * this activity. See "Tabs" in docs/DESIGN.md.
 */
class MainActivity : Activity() {

    private lateinit var view: TerminalView
    private lateinit var header: HeaderBar
    private lateinit var panel: HostsPanel
    private lateinit var settingsPanel: SettingsPanel
    private lateinit var scrim: View
    private lateinit var root: FrameLayout
    private lateinit var column: LinearLayout

    /** The system's colors for the header, the panels and the menus. */
    private lateinit var ui: UiColors

    private val app get() = application as App

    private val tabs = mutableListOf<Tab>()

    /** The tab shown; null only in a window without tabs. Read on the event threads too. */
    @Volatile
    private var active: Tab? = null

    /** Runs after any window, this one too, changed the hosts. */
    private val onHostsChanged: () -> Unit = {
        // A deleted host stays in its open tabs.
        for (tab in tabs) tab.host = app.store.get(tab.host.id) ?: tab.host
        render()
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
        ui = UiColors.of(this)
        // Touch decorView first: on API 33, insetsController throws if the decor view does not exist yet.
        window.decorView.setBackgroundColor(TerminalColors.BACKGROUND)
        applyBarsAppearance()
        // Edge to edge on every API level, as API 35 does by itself. Without this, on API 33 the
        // decor view takes the insets, applyInsets() never runs, and the panels cover the header.
        // Deprecated from API 35 only because it is always false there.
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)

        view = TerminalView(this)
        scrim = View(this)

        view.onHostsRequest = { openPanel() }
        view.onReconnectRequest = { active?.let { connect(it) } ?: openPanel() }
        view.onNewWindowRequest = { openNewWindow() }
        view.onCloseTabRequest = { active?.let { closeTab(it) } ?: finishAndRemoveTask() }
        view.onSwitchTabRequest = { delta -> switchTab(delta) }
        view.onSettingsRequest = { openSettings() }
        view.onGridSizeChanged = { cols, rows, cellW, cellH ->
            for (tab in tabs) tab.session?.resize(cols, rows, cellW, cellH)
        }
        scrim.setOnClickListener { closePanel() }
        scrim.visibility = View.GONE

        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        root = FrameLayout(this).apply {
            addView(column)
            addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        installChrome()
        root.setOnApplyWindowInsetsListener { _, insets ->
            applyInsets(insets)
            WindowInsets.CONSUMED
        }
        setContentView(root)

        app.windows++
        app.store.addListener(onHostsChanged)
        app.settings.addListener(onSettingsChanged)
        onSettingsChanged()
        startTabs(savedInstanceState)
        CrashLog.take(this)?.let { showCrashReport(it) }
    }

    /** The header (above the terminal) and the panels (above the scrim), in the colors of [ui]. Replaces the old ones. */
    private fun installChrome() {
        if (::header.isInitialized) {
            column.removeView(header)
            panels.forEach { root.removeView(it) }
        }
        val mono = view.regularTypeface
        header = HeaderBar(this, ui).apply {
            onNewTab = { if (openPanelView != null) closePanel() else openPanel() }
            onMenu = { anchor -> showMenu(anchor) }
            onTabSelect = { i -> tabs.getOrNull(i)?.let { selectTab(it) } }
            onTabClose = { i -> tabs.getOrNull(i)?.let { closeTab(it) } }
        }
        panel = HostsPanel(this, mono, ui).apply { actions = panelActions }
        settingsPanel = SettingsPanel(this, mono, ui).apply { actions = settingsActions }
        column.addView(header, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(HEADER_HEIGHT_DP)))
        for (p in panels) {
            p.visibility = View.GONE
            root.addView(p, FrameLayout.LayoutParams(dp(PANEL_WIDTH_DP), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
        }
    }

    /**
     * Light caption buttons and status bar icons on a dark header, dark ones on a light header.
     * From API 35, our header is drawn inside the caption bar; the system keeps its own buttons on top.
     */
    private fun applyBarsAppearance() {
        val light = WindowInsetsController.APPEARANCE_LIGHT_CAPTION_BARS or WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        val transparent = if (Build.VERSION.SDK_INT >= 35) WindowInsetsController.APPEARANCE_TRANSPARENT_CAPTION_BAR_BACKGROUND else 0
        window.insetsController?.setSystemBarsAppearance((if (ui.dark) 0 else light) or transparent, light or transparent)
    }

    /**
     * The activity handles uiMode itself, so that the sessions live on. When the system
     * colors change (dark theme on or off), make the header and the panels again in the new ones.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val next = UiColors.of(this)
        if (next == ui) return
        ui = next
        closePanel()
        applyBarsAppearance()
        installChrome()
        onSettingsChanged()
        render()
        root.requestApplyInsets()
    }

    /**
     * After Android recreated this window: the tabs it had, connected again. In the only
     * window: a tab on the last used host. In another window, or on the first start: no tab,
     * and the hosts panel is open.
     */
    private fun startTabs(state: Bundle?) {
        val hosts = state?.getStringArrayList(STATE_TAB_HOSTS)?.mapNotNull { app.store.get(it) }
            ?: listOfNotNull(if (app.windows == 1) app.store.last() else null)
        hosts.mapTo(tabs) { Tab(it) }
        val first = tabs.getOrNull(state?.getInt(STATE_ACTIVE_TAB) ?: 0) ?: tabs.firstOrNull()
        // Read the key once for all tabs. Only the shown tab counts as a use of its host.
        val key = app.appKey.privateKey()
        try {
            for (tab in tabs) connect(tab, key, markUsed = tab === first)
        } finally {
            key?.fill(0)
        }
        selectTab(first)
        if (tabs.isEmpty()) view.post { openPanel() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_TAB_HOSTS, ArrayList(tabs.map { it.host.id }))
        outState.putInt(STATE_ACTIVE_TAB, tabs.indexOf(active))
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
            .setTitle("guiltty had an internal error last time")
            .setMessage("You can copy the details and send them to the developer.\n\n" + report.take(600))
            .setPositiveButton("Copy details") { _, _ -> view.copyToClipboard(report, "Details copied") }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onDestroy() {
        app.store.removeListener(onHostsChanged)
        app.settings.removeListener(onSettingsChanged)
        app.windows--
        tabs.forEach { it.release() }
        super.onDestroy()
    }

    // ---- Tabs ----------------------------------------------------------------------------

    /** Opens [host] in a new tab at the end, and shows it. */
    private fun openTab(host: Host) {
        closePanel()
        val tab = Tab(host)
        tabs.add(tab)
        connect(tab)
        selectTab(tab)
    }

    /** Shows [tab]; null in a window without tabs. */
    private fun selectTab(tab: Tab?) {
        if (tab !== active) {
            view.cancelComposition()
            active = tab
        }
        render()
        view.requestFocus()
    }

    private fun switchTab(delta: Int) {
        if (tabs.isEmpty()) return
        selectTab(tabs[Math.floorMod(tabs.indexOf(active) + delta, tabs.size)])
    }

    /** Closing the last tab closes the window, like gnome-terminal. */
    private fun closeTab(tab: Tab) {
        val i = tabs.indexOf(tab)
        if (i < 0) return
        tab.release()
        tabs.removeAt(i)
        if (tabs.isEmpty()) {
            view.session = null
            finishAndRemoveTask()
            return
        }
        if (tab === active) selectTab(tabs[i.coerceAtMost(tabs.size - 1)]) else render()
    }

    /**
     * In desktop windowing the header goes into the caption bar, between the system
     * elements. Without a caption bar (full screen) the header gets its own row.
     */
    private fun applyInsets(insets: WindowInsets) {
        val caption = insets.getInsets(WindowInsets.Type.captionBar())
        val bars = insets.getInsets(WindowInsets.Type.systemBars())
        val ime = insets.getInsets(WindowInsets.Type.ime())
        val statusTop = insets.getInsets(WindowInsets.Type.statusBars()).top

        val inCaption = caption.top > 0
        val bottom = max(bars.bottom, ime.bottom)

        val captionRects = if (Build.VERSION.SDK_INT >= 35 && inCaption) {
            insets.getBoundingRects(WindowInsets.Type.captionBar())
        } else {
            emptyList()
        }
        val headerTop = if (inCaption) 0 else statusTop
        val headerHeight = if (inCaption) caption.top else statusTop + dp(HEADER_HEIGHT_DP)
        header.layoutParams = header.layoutParams.apply { height = headerHeight }
        header.setInsets(bars.left, bars.right, headerTop, captionRects)
        view.setPadding(bars.left, 0, bars.right, bottom)

        // The panels open below the caption bar, so its system elements are not in their way.
        panelArea = Rect(bars.left, headerHeight, bars.right, bottom)
        placePanels()
    }

    /** Space the panels must keep free: left and right insets, the header, the bottom inset. */
    private var panelArea = Rect()

    /**
     * The hosts panel drops down from "+" in the header, the settings panel from "⋮" at the
     * right end. Both stay inside the window.
     */
    private fun placePanels() {
        val margin = dp(8)
        val area = panelArea
        val width = if (root.width > 0) {
            minOf(dp(PANEL_WIDTH_DP), max(0, root.width - area.left - area.right - 2 * margin))
        } else {
            dp(PANEL_WIDTH_DP)
        }
        val minLeft = area.left + margin
        val maxLeft = max(minLeft, root.width - area.right - margin - width)
        for (p in panels) {
            val left = header.left + if (p === panel) header.newTabLeft else header.menuRight - width
            p.layoutParams = (p.layoutParams as FrameLayout.LayoutParams).apply {
                topMargin = area.top
                marginStart = left.coerceIn(minLeft, maxLeft)
                bottomMargin = area.bottom + margin
                this.width = width
            }
        }
    }

    // ---- Panels --------------------------------------------------------------------------

    private val panels: List<View> get() = listOf(panel, settingsPanel)

    /** The open panel, hosts or settings. Only one is open at a time. */
    private val openPanelView: View? get() = panels.find { it.visibility == View.VISIBLE }

    /** Registered only while a panel is open, so that Back closes the panel and not the window. */
    private val closePanelOnBack = OnBackInvokedCallback { closePanel() }

    private fun showPanel(p: View) {
        placePanels()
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
        panel.show(app.store.hosts, active?.host)
    }

    private fun openSettings() {
        settingsPanel.showKey(app.appKey.fingerprint())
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

    /** The "⋮" menu: what is about the app, not about one host. */
    private fun showMenu(anchor: View) {
        closePanel()
        UiMenu(this, ui)
            .add("New window") { openNewWindow() }
            .add("Copy public key") { copyPublicKey() }
            .add("Settings\u2026") { openSettings() }
            .show(anchor)
    }

    /** Copies this device's public key, to add it to authorized_keys on a server. */
    private fun copyPublicKey() {
        runCatching { app.appKey.publicKey() }
            .onSuccess { view.copyToClipboard(it, "Public key copied") }
            .onFailure { view.showNotice("The key cannot be read") }
    }

    private val settingsActions = object : SettingsPanel.Actions {
        override fun change(settings: Settings) = app.settings.save(settings)
        override fun copyPublicKey() = this@MainActivity.copyPublicKey()
        override fun openPrivacyPolicy() = view.openLink(PRIVACY_POLICY_URL)
        override fun close() = closePanel()
    }

    private val panelActions = object : HostsPanel.Actions {
        override fun open(host: Host) = openTab(host)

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

    /**
     * Connects [tab] to its host, in place of its old session. Password and host key
     * questions are asked inside the terminal, like the ssh command.
     */
    private fun connect(tab: Tab) {
        val key = app.appKey.privateKey()
        try {
            connect(tab, key, markUsed = true)
        } finally {
            key?.fill(0)
        }
    }

    /** [key]: this device's private key, which the caller clears afterwards. */
    private fun connect(tab: Tab, key: ByteArray?, markUsed: Boolean) {
        tab.release()
        if (markUsed) tab.host = app.store.markUsed(tab.host)
        tab.title = ""
        val host = tab.host
        val (cols, rows) = view.gridSize()
        tab.session = Session(
            host.host, host.port, host.user, app.knownHostsFile.path, key, host.command,
            cols, rows, Listener(tab),
        )
        render()
    }

    /** Events of the session of [tab]. [Session] drops the events of a released one. */
    private inner class Listener(private val tab: Tab) : Session.Listener {
        override fun onDirty() {
            if (tab === active) view.postInvalidateOnAnimation()
        }

        override fun onTitle(title: String) {
            // Shells and editors often set the same title again on every prompt.
            if (title == tab.title) return
            tab.title = title
            render()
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
            app.store.setLastAuth(tab.host.id, auth)
        }

        override fun onClosed() {
            render()
            if (tab === active) view.invalidate()
        }
    }

    /**
     * Shows the state of the tabs: the active tab's session in the terminal, its label as the
     * window title, and all tabs in the header. Call it after any change to a tab.
     */
    private fun render() {
        val tab = active
        val s = tab?.session
        if (view.session !== s) view.session = s
        val label = tab?.label ?: getString(R.string.app_name)
        if (title?.toString() != label) title = label
        val items = tabs.map {
            val address = it.host.address
            HeaderBar.TabItem(it.label, if (it.isClosed) "$address \u2014 disconnected" else address, it.isClosed)
        }
        header.show(items, tabs.indexOf(tab))
    }

    companion object {
        private const val PANEL_WIDTH_DP = 560
        private const val HEADER_HEIGHT_DP = 36
        private const val STATE_TAB_HOSTS = "tabHostIds"
        private const val STATE_ACTIVE_TAB = "activeTab"

        /** Made from docs/privacy.md by GitHub Pages. */
        private const val PRIVACY_POLICY_URL = "https://hidai.github.io/guiltty/privacy/"
    }
}
