package io.github.hidai.guiltty

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView

/**
 * A menu in the colors of [ui], like the panels: a rounded container with a pill under the
 * item that the pointer or the keyboard is on. It takes the place of PopupMenu and the
 * context menu, whose look comes from the system theme and is not the same on every device.
 * Keys: Up / Down to choose, Enter to run, Esc to close.
 */
class UiMenu(private val context: Context, private val ui: UiColors) {

    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = context.dp(6)
        setPadding(pad, pad, pad, pad)
        background = context.rounded(ui.surfaceContainer, 16)
    }

    private val popup = PopupWindow(list, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
        // The rounded background is the list's own; the window has none, but needs one for the shadow.
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        elevation = context.dp(8).toFloat()
        isOutsideTouchable = true
    }

    /** Adds an item. A disabled one is shown, but cannot be chosen. */
    fun add(title: String, enabled: Boolean = true, action: () -> Unit): UiMenu {
        val item = TextView(context).apply {
            text = title
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            minWidth = context.dp(MIN_WIDTH_DP)
            setPadding(context.dp(12), 0, context.dp(24), 0)
            setTextColor(if (enabled) ui.onSurface else ui.faint)
            isEnabled = enabled
            isFocusable = enabled
            if (enabled) {
                background = context.ripple(ui, 10)
                setOnClickListener {
                    popup.dismiss()
                    action()
                }
                // Only a focusable item gets keys.
                setOnKeyListener { _, keyCode, event ->
                    val esc = keyCode == KeyEvent.KEYCODE_ESCAPE
                    if (esc && event.action == KeyEvent.ACTION_UP) popup.dismiss()
                    esc
                }
            }
        }
        list.addView(item, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(ITEM_HEIGHT_DP)))
        return this
    }

    /** Shows the menu under [anchor], its right edge under the anchor's. */
    fun show(anchor: View) {
        popup.showAsDropDown(anchor, 0, context.dp(4), Gravity.END)
    }

    /** Shows the menu at ([x], [y]) in [parent], like a context menu: kept inside the window. */
    fun showAt(parent: View, x: Float, y: Float) {
        list.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val w = list.measuredWidth
        val h = list.measuredHeight
        val at = IntArray(2)
        parent.getLocationInWindow(at)
        val root = parent.rootView
        var left = at[0] + x.toInt()
        var top = at[1] + y.toInt()
        if (left + w > root.width) left -= w
        if (top + h > root.height) top -= h
        popup.showAtLocation(parent, Gravity.NO_GRAVITY, left.coerceAtLeast(0), top.coerceAtLeast(0))
    }

    private companion object {
        const val ITEM_HEIGHT_DP = 36
        const val MIN_WIDTH_DP = 160
    }
}
