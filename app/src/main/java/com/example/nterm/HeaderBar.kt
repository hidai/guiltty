package com.example.nterm

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The window header: the host button ("home ▾") and the address.
 *
 * In desktop windowing it is drawn inside the system caption bar, next to the system
 * buttons, so the terminal does not lose any space.
 */
class HeaderBar(context: Context, monospace: Typeface) : LinearLayout(context) {

    var onHostButton: (() -> Unit)? = null

    // An inactive window gets grey text, like the system caption bar it replaces.
    private val button = TextView(context).apply {
        setTextColor(windowFocusColors(UiColors.HEADER_TEXT, UiColors.HEADER_FAINT))
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(10), 0, context.dp(10), 0)
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = context.dp(240)
        contentDescription = "Hosts"
        isFocusable = true
        background = RippleDrawable(
            ColorStateList.valueOf(UiColors.HEADER_PRESSED),
            context.rounded(UiColors.HEADER_BUTTON, 6),
            null,
        )
        setOnClickListener { onHostButton?.invoke() }
    }

    private val address = context.label("", UiColors.HEADER_DIM, 12f, monospace).apply {
        setTextColor(windowFocusColors(UiColors.HEADER_DIM, UiColors.HEADER_FAINT))
        gravity = Gravity.CENTER_VERTICAL
        setPadding(context.dp(10), 0, 0, 0)
        isSingleLine = true
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(UiColors.HEADER)
        val buttonHeight = context.dp(26)
        addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, buttonHeight))
        addView(address, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        show(null)
    }

    /** [host] null: no host yet. */
    fun show(host: Host?, disconnected: Boolean = false) {
        button.text = "${host?.name ?: "Hosts"} \u25BE"
        val addressText = host?.address.orEmpty()
        address.text = if (disconnected) "$addressText \u2014 disconnected" else addressText
    }

    /** Leaves room for the system caption buttons on the left and right. */
    fun setReserved(left: Int, right: Int, top: Int) {
        setPadding(left + context.dp(6), top, right + context.dp(6), 0)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // The caption bar area drags the window by default. Ask for clicks on the button.
        button.systemGestureExclusionRects = listOf(Rect(0, 0, button.width, button.height))
    }

    private fun windowFocusColors(focused: Int, unfocused: Int) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_window_focused), intArrayOf()),
        intArrayOf(focused, unfocused),
    )
}
