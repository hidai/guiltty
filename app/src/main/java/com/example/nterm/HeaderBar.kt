package com.example.nterm

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The window header: the tabs, then "+", which opens the hosts panel to open a new tab, and
 * "⋮" at the right end for the app menu (new window, public key, settings).
 * Tabs share the width and get narrower when there are many, then they scroll; "+" always
 * stays visible right after them.
 *
 * In desktop windowing it is drawn inside the system caption bar, next to the system
 * buttons, so the terminal does not lose any space.
 */
class HeaderBar(context: Context) : ViewGroup(context) {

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

    // An inactive window gets grey text, like the system caption bar it replaces.
    private val newTab = TextView(context).apply {
        text = "+"
        textSize = 18f
        gravity = Gravity.CENTER
        setTextColor(windowFocusColors(UiColors.HEADER_DIM, UiColors.HEADER_FAINT))
        contentDescription = "New tab"
        tooltipText = "New tab (Ctrl+Shift+T)"
        isFocusable = true
        background = ripple(null)
        setOnClickListener { onNewTab?.invoke() }
    }

    private val menu = MoreButton().apply {
        contentDescription = "Menu"
        tooltipText = "Menu"
        isFocusable = true
        background = ripple(null)
        setOnClickListener { onMenu?.invoke(this) }
    }

    init {
        setBackgroundColor(UiColors.HEADER)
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
        tabViews.getOrNull(active)?.let { v -> v.post { v.requestRectangleOnScreen(Rect(0, 0, v.width, v.height)) } }
    }

    /** Leaves room for the system caption buttons on the left and right. */
    fun setReserved(left: Int, right: Int, top: Int) {
        setPadding(left + context.dp(6), top, right + context.dp(6), 0)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val button = context.dp(BUTTON_HEIGHT_DP)
        val height = resolveSize(paddingTop + button, heightMeasureSpec)
        val exactButton = MeasureSpec.makeMeasureSpec(button, MeasureSpec.EXACTLY)
        newTab.measure(exactButton, exactButton)
        menu.measure(exactButton, exactButton)

        // Room for the tabs: all but "+" and "⋮", and a gap before each of them.
        val free = (width - paddingLeft - paddingRight - 2 * (button + context.dp(GAP_DP))).coerceAtLeast(0)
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
        val top = paddingTop + (b - t - paddingTop - paddingBottom - button) / 2
        var x = paddingLeft
        scroll.layout(x, top, x + scroll.measuredWidth, top + scroll.measuredHeight)
        if (tabViews.isNotEmpty()) x += scroll.measuredWidth + context.dp(GAP_DP)
        newTab.layout(x, top, x + button, top + button)
        val right = r - l - paddingRight
        menu.layout(right - button, top, right, top + button)
        // The caption bar area drags the window by default. Ask for clicks on the buttons.
        for (v in tabViews + newTab + menu) {
            v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
        }
    }

    /** Three dots one above the other, the sign for a menu (like the Googlebook Terminal). */
    private inner class MoreButton : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            paint.color = if (hasWindowFocus()) UiColors.HEADER_TEXT else UiColors.HEADER_FAINT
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
     * The active tab is light, with a bar under it; others are divided by thin lines.
     */
    private inner class TabView(private val index: Int) : LinearLayout(context) {
        private val text = context.label("", UiColors.HEADER_DIM, 12f).apply {
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
        }
        private val close = TextView(context).apply {
            text = "\u00D7"
            textSize = 14f
            gravity = Gravity.CENTER
            contentDescription = "Close tab"
            tooltipText = "Close tab (Ctrl+Shift+W)"
            setTextColor(windowFocusColors(UiColors.HEADER_DIM, UiColors.HEADER_FAINT))
            background = ripple(null)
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
            this.item = item
            this.active = active
            this.divider = divider
            text.text = item.label
            tooltipText = item.tooltip.ifEmpty { null }
            val color = when {
                item.disconnected -> UiColors.HEADER_FAINT
                active -> UiColors.HEADER_TEXT
                else -> UiColors.HEADER_DIM
            }
            text.setTextColor(windowFocusColors(color, UiColors.HEADER_FAINT))
            text.setTypeface(null, (if (active) Typeface.BOLD else Typeface.NORMAL) or (if (item.disconnected) Typeface.ITALIC else 0))
            background = ripple(if (active) UiColors.HEADER_TAB_ACTIVE else null)
            isSelected = active
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (active) {
                paint.color = if (hasWindowFocus()) UiColors.ACCENT else UiColors.HEADER_FAINT
                val bar = context.dp(2).toFloat()
                val inset = context.dp(8).toFloat()
                canvas.drawRoundRect(inset, height - bar, width - inset, height.toFloat(), bar / 2, bar / 2, paint)
            } else if (divider) {
                paint.color = UiColors.HEADER_DIVIDER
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

    /** A pressed effect over [color], or over nothing. */
    private fun ripple(color: Int?): Drawable = RippleDrawable(
        ColorStateList.valueOf(UiColors.HEADER_PRESSED),
        color?.let { context.rounded(it, 6) },
        context.rounded(UiColors.HEADER_PRESSED, 6),
    )

    private fun windowFocusColors(focused: Int, unfocused: Int) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_window_focused), intArrayOf()),
        intArrayOf(focused, unfocused),
    )

    private companion object {
        const val BUTTON_HEIGHT_DP = 28
        const val GAP_DP = 4
        const val TAB_MIN_WIDTH_DP = 96
        const val TAB_MAX_WIDTH_DP = 180
    }
}
