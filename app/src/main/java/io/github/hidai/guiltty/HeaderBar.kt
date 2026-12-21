package io.github.hidai.guiltty

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/**
 * The window header: the tabs, then "+", which opens the hosts panel to open a new tab, and
 * "⋮" at the right end for the app menu (new window, public key, settings).
 * Tabs share the width and get narrower when there are many, then they scroll; "+" always
 * stays visible right after them.
 *
 * In desktop windowing it is drawn inside the system caption bar, next to the system
 * buttons, so the terminal does not lose any space.
 */
class HeaderBar(context: Context, private val ui: UiColors) : ViewGroup(context) {

    /** A tab as the header shows it. [tooltip]: the address and whether it is connected. */
    data class TabItem(val label: String, val tooltip: String, val disconnected: Boolean)

    var onNewTab: (() -> Unit)? = null
    var onTabSelect: ((Int) -> Unit)? = null
    var onTabClose: ((Int) -> Unit)? = null

    /** "⋮" was clicked: show the app menu under the given view. */
    var onMenu: ((View) -> Unit)? = null

    private val tabs = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val tabViews = mutableListOf<TabView>()

    private val scroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    private val newTab = PlusButton().apply {
        contentDescription = "New tab"
        tooltipText = "New tab (Ctrl+Shift+T)"
        isFocusable = true
        background = ripple()
        setOnClickListener { onNewTab?.invoke() }
    }

    private val menu = MoreButton().apply {
        contentDescription = "Menu"
        tooltipText = "Menu"
        isFocusable = true
        background = ripple()
        setOnClickListener { onMenu?.invoke(this) }
    }

    init {
        setBackgroundColor(ui.surfaceContainer)
        addView(scroll)
        addView(newTab)
        addView(menu)
    }

    /** The left edge of "+" in this view: the hosts panel drops down from there. */
    val newTabLeft: Int get() = newTab.left

    /** The right edge of "⋮" in this view: the settings panel drops down from there. */
    val menuRight: Int get() = menu.right

    private var shownActive = -1

    /** [active] is -1 when the window has no tab. */
    fun show(items: List<TabItem>, active: Int) {
        val countChanged = tabViews.size != items.size
        while (tabViews.size < items.size) {
            val v = TabView(tabViews.size)
            tabViews.add(v)
            tabs.addView(v, LinearLayout.LayoutParams(context.dp(TAB_MAX_WIDTH_DP), LayoutParams.MATCH_PARENT))
        }
        while (tabViews.size > items.size) {
            tabs.removeView(tabViews.removeAt(tabViews.size - 1))
        }
        items.forEachIndexed { i, item ->
            // A line between two tabs, but not next to the active one: its background is enough.
            val divider = i < items.size - 1 && i != active && i + 1 != active
            tabViews[i].bind(item, i == active, divider)
        }
        // Adding and removing tabs asks for a layout by itself; nothing else changes sizes.
        if (!countChanged && active == shownActive) return
        shownActive = active
        // Keep the active tab in sight, after the layout gave it its place.
        tabViews.getOrNull(active)?.let { v -> v.post { v.scrollIntoView() } }
    }

    private var insetLeft = 0
    private var insetRight = 0
    private var insetTop = 0
    private var captionRects = emptyList<Rect>()

    /** Where the content starts and ends, after the insets and the system caption elements. */
    private var contentLeft = 0
    private var contentRight = 0

    /**
     * [left], [right], [top]: the window insets. [captionRects]: the system elements in the
     * caption bar (app icon, window buttons), in window coordinates; this view starts at the
     * left edge of the window.
     *
     * Which side each one is on is decided in [onMeasure], with the width this view really
     * has: when the insets come, the window may not be laid out yet, or still have its old size.
     */
    fun setInsets(left: Int, right: Int, top: Int, captionRects: List<Rect>) {
        if (left == insetLeft && right == insetRight && top == insetTop && captionRects == this.captionRects) return
        insetLeft = left
        insetRight = right
        insetTop = top
        this.captionRects = captionRects
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        var reservedLeft = 0
        var reservedRight = 0
        for (r in captionRects) {
            if (r.centerX() < width / 2) reservedLeft = max(reservedLeft, r.right)
            else reservedRight = max(reservedRight, width - r.left)
        }
        contentLeft = insetLeft + reservedLeft + context.dp(6)
        contentRight = width - insetRight - reservedRight - context.dp(6)
        val button = context.dp(BUTTON_HEIGHT_DP)
        val height = resolveSize(insetTop + button, heightMeasureSpec)
        val exactButton = MeasureSpec.makeMeasureSpec(button, MeasureSpec.EXACTLY)
        newTab.measure(exactButton, exactButton)
        menu.measure(exactButton, exactButton)

        // Room for the tabs: all but "+" and "⋮", and a gap before each of them.
        val free = (contentRight - contentLeft - 2 * (button + context.dp(GAP_DP))).coerceAtLeast(0)
        if (tabViews.isNotEmpty()) {
            val tabWidth = (free / tabViews.size).coerceIn(context.dp(TAB_MIN_WIDTH_DP), context.dp(TAB_MAX_WIDTH_DP))
            var resized = false
            for (v in tabViews) {
                if (v.layoutParams.width == tabWidth) continue
                v.layoutParams.width = tabWidth
                resized = true
            }
            // Measure them again below, without asking for one more layout pass. The tabs get
            // new exact sizes; their parents get the same specs, so they must be told.
            if (resized) {
                tabs.forceLayout()
                scroll.forceLayout()
            }
        }
        scroll.measure(MeasureSpec.makeMeasureSpec(free, MeasureSpec.AT_MOST), exactButton)
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val button = newTab.measuredHeight
        val top = insetTop + (b - t - insetTop - button) / 2
        var x = contentLeft
        scroll.layout(x, top, x + scroll.measuredWidth, top + scroll.measuredHeight)
        if (tabViews.isNotEmpty()) x += scroll.measuredWidth + context.dp(GAP_DP)
        newTab.layout(x, top, x + button, top + button)
        menu.layout(contentRight - button, top, contentRight, top + button)
        // The caption bar area drags the window by default. Ask for clicks on the buttons.
        for (v in tabViews + newTab + menu) {
            v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
        }
    }

    /** "+", drawn rather than a glyph: fonts put the glyph off the middle, lower than the dots. */
    private inner class PlusButton : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            // An inactive window gets grey, like the system caption bar it replaces.
            paint.color = if (hasWindowFocus()) ui.onSurfaceVariant else ui.faint
            paint.strokeWidth = context.dp(3) / 2f
            val arm = context.dp(6).toFloat()
            val cx = width / 2f
            val cy = height / 2f
            canvas.drawLine(cx - arm, cy, cx + arm, cy, paint)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, paint)
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            invalidate()
        }
    }

    /** Three dots one above the other, the sign for a menu (like the Googlebook Terminal). */
    private inner class MoreButton : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            paint.color = if (hasWindowFocus()) ui.onSurfaceVariant else ui.faint
            val r = context.dp(2).toFloat() * 0.9f
            val gap = context.dp(5).toFloat()
            val cx = width / 2f
            val cy = height / 2f
            for (i in -1..1) canvas.drawCircle(cx, cy + i * gap, r, paint)
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            invalidate()
        }
    }

    /**
     * One tab: its label and a close button. Middle click closes it too, like in a browser.
     * The active tab is a pill in the secondary container color (grey in a window without
     * focus); others are divided by thin lines.
     */
    private inner class TabView(private val index: Int) : LinearLayout(context) {
        private val text = context.label("", ui.onSurfaceVariant, 12f).apply {
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
        }
        private val close = TextView(context).apply {
            text = "\u00D7"
            textSize = 14f
            gravity = Gravity.CENTER
            contentDescription = "Close tab"
            tooltipText = "Close tab (Ctrl+Shift+W)"
            setTextColor(windowFocusColors(ui.onSurfaceVariant, ui.faint))
            background = ripple()
            setOnClickListener { onTabClose?.invoke(index) }
        }
        private val paint = Paint()
        private var item: TabItem? = null
        private var active = false
        private var divider = false

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setWillNotDraw(false)
            setPadding(context.dp(10), 0, context.dp(4), 0)
            val h = context.dp(20)
            addView(text, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(close, LayoutParams(h, h).apply { marginStart = context.dp(4) })
            setOnClickListener { onTabSelect?.invoke(index) }
            setOnGenericMotionListener { _, e ->
                val middle = e.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE &&
                    e.actionButton == MotionEvent.BUTTON_TERTIARY
                if (middle) onTabClose?.invoke(index)
                middle
            }
        }

        fun bind(item: TabItem, active: Boolean, divider: Boolean) {
            if (item == this.item && active == this.active && divider == this.divider) return
            // The look depends only on these two; a new title alone keeps it.
            val restyle = this.item?.disconnected != item.disconnected || active != this.active || this.item == null
            this.item = item
            this.active = active
            this.divider = divider
            text.text = item.label
            tooltipText = item.tooltip.ifEmpty { null }
            if (restyle) {
                val color = when {
                    item.disconnected -> ui.faint
                    active -> ui.onSecondaryContainer
                    else -> ui.onSurfaceVariant
                }
                text.setTextColor(windowFocusColors(color, ui.faint))
                text.typeface = Typeface.create(if (active) MEDIUM else Typeface.DEFAULT, if (item.disconnected) Typeface.ITALIC else Typeface.NORMAL)
                background = if (active) activeBackground() else ripple()
                isSelected = active
            }
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (divider) {
                paint.color = ui.outlineVariant
                val h = context.dp(14).toFloat()
                val x = width - context.dp(1).toFloat()
                canvas.drawRect(x, (height - h) / 2, width.toFloat(), (height + h) / 2, paint)
            }
        }

        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            invalidate()
        }
    }

    private fun ripple() = context.ripple(ui, PILL_DP)

    /** The active tab: tinted while the window has focus, grey without it. */
    private fun activeBackground() = context.ripple(
        ui,
        PILL_DP,
        stateDrawable(
            android.R.attr.state_window_focused,
            context.rounded(ui.secondaryContainer, PILL_DP),
            context.rounded(ui.surfaceContainerHighest, PILL_DP),
        ),
    )

    private companion object {
        const val BUTTON_HEIGHT_DP = 28
        const val GAP_DP = 4
        const val TAB_MIN_WIDTH_DP = 96
        const val TAB_MAX_WIDTH_DP = 180
    }
}
