package com.example.nterm

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.view.Gravity
import android.view.View
import android.widget.TextView
import kotlin.math.roundToInt

/** Colors for the app's own UI, matched to the terminal colors. */
object UiColors {
    // Must match DEFAULT_BG / DEFAULT_FG in core/src/palette.rs.
    const val BACKGROUND = 0xFF000000.toInt()
    const val TEXT = 0xFFFFFFFF.toInt()

    const val PANEL = 0xFF241F31.toInt()
    const val SELECTED = 0xFF3D3846.toInt()
    const val DIM = 0xFF9A9996.toInt()
    const val ACCENT = 0xFF2A7BDE.toInt()

    // The window header is light, like the system caption bar of other apps.
    const val HEADER = 0xFFEDF0F2.toInt()
    const val HEADER_TAB_ACTIVE = 0xFFFFFFFF.toInt()
    const val HEADER_DIVIDER = 0xFFC7CCD1.toInt()
    const val HEADER_PRESSED = 0xFFC7CCD1.toInt()
    const val HEADER_TEXT = 0xFF1F1F1F.toInt()
    const val HEADER_DIM = 0xFF5F6368.toInt()
    const val HEADER_FAINT = 0xFF9AA0A6.toInt()
}

fun Context.dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).roundToInt()

fun Context.rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
}

/** A text that ends with "…" when it does not fit. */
fun Context.label(text: String, color: Int, size: Float, typeface: Typeface = Typeface.DEFAULT) =
    TextView(this).apply {
        this.text = text
        setTextColor(color)
        textSize = size
        this.typeface = typeface
        ellipsize = TextUtils.TruncateAt.END
    }

fun Context.button(text: String, onClick: () -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    setOnClickListener { onClick() }
}

/** A row with [main] taking the free width and a button on the right. */
fun LinearLayout.withButton(main: View, text: String, onClick: () -> Unit) = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    addView(main, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    addView(
        context.button(text, onClick),
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
        },
    )
}

/** Layout params in a vertical panel: full width, [topDp] below the view before it. */
fun LinearLayout.below(topDp: Int, height: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height, weight).apply { topMargin = context.dp(topDp) }

/** The look of the hosts and settings panels. */
fun LinearLayout.panelStyle() {
    orientation = LinearLayout.VERTICAL
    background = context.rounded(UiColors.PANEL, 12)
    elevation = context.dp(8).toFloat()
    val pad = context.dp(12)
    setPadding(pad, pad, pad, pad)
}

fun Context.appVersion(): String = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
