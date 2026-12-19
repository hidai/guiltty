package io.github.hidai.guiltty

import android.R as AR
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.widget.Button
import android.widget.LinearLayout
import android.view.Gravity
import android.view.View
import android.widget.TextView
import kotlin.math.roundToInt

/** The terminal's default colors. Must match DEFAULT_BG / DEFAULT_FG in core/src/palette.rs. */
object TerminalColors {
    const val BACKGROUND = 0xFF000000.toInt()
    const val TEXT = 0xFFFFFFFF.toInt()
}

/**
 * Colors for the app's own UI (header, panels, menus): the system's colors, as Material 3
 * roles. So the UI follows the wallpaper colors and the dark theme, like the rest of the
 * system. The terminal keeps its own colors ([TerminalColors]).
 */
data class UiColors(
    val dark: Boolean,
    val surfaceContainer: Int,
    val surfaceContainerHighest: Int,
    val onSurface: Int,
    val onSurfaceVariant: Int,
    val outline: Int,
    val outlineVariant: Int,
    val primary: Int,
    val onPrimary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val error: Int,
) {
    /** Text that cannot be used now, and all text in a window without focus. */
    val faint = withAlpha(onSurface, 0.38f)

    /** The layer over a pressed, hovered or focused item. */
    val stateLayer = withAlpha(onSurface, 0.12f)

    companion object {
        fun of(context: Context): UiColors {
            val dark = context.resources.configuration.isNightModeActive
            fun c(lightId: Int, darkId: Int) = context.getColor(if (dark) darkId else lightId)
            fun c(id: Int) = context.getColor(id)

            if (Build.VERSION.SDK_INT >= 34) {
                return UiColors(
                    dark = dark,
                    surfaceContainer = c(AR.color.system_surface_container_light, AR.color.system_surface_container_dark),
                    surfaceContainerHighest = c(AR.color.system_surface_container_highest_light, AR.color.system_surface_container_highest_dark),
                    onSurface = c(AR.color.system_on_surface_light, AR.color.system_on_surface_dark),
                    onSurfaceVariant = c(AR.color.system_on_surface_variant_light, AR.color.system_on_surface_variant_dark),
                    outline = c(AR.color.system_outline_light, AR.color.system_outline_dark),
                    outlineVariant = c(AR.color.system_outline_variant_light, AR.color.system_outline_variant_dark),
                    primary = c(AR.color.system_primary_light, AR.color.system_primary_dark),
                    onPrimary = c(AR.color.system_on_primary_light, AR.color.system_on_primary_dark),
                    secondaryContainer = c(AR.color.system_secondary_container_light, AR.color.system_secondary_container_dark),
                    onSecondaryContainer = c(AR.color.system_on_secondary_container_light, AR.color.system_on_secondary_container_dark),
                    error = c(AR.color.system_error_light, AR.color.system_error_dark),
                )
            }
            // API 33 has only the tonal palettes. Take the tones the Material 3 roles use;
            // tones between two palette steps are mixed from them. There is no error palette:
            // use the Material 3 baseline error color.
            return if (dark) {
                UiColors(
                    dark = true,
                    surfaceContainer = blend(c(AR.color.system_neutral1_900), c(AR.color.system_neutral1_800), 0.2f), // 12
                    surfaceContainerHighest = blend(c(AR.color.system_neutral1_800), c(AR.color.system_neutral1_700), 0.2f), // 22
                    onSurface = c(AR.color.system_neutral1_100), // 90
                    onSurfaceVariant = c(AR.color.system_neutral2_200), // 80
                    outline = c(AR.color.system_neutral2_400), // 60
                    outlineVariant = c(AR.color.system_neutral2_700), // 30
                    primary = c(AR.color.system_accent1_200), // 80
                    onPrimary = c(AR.color.system_accent1_800), // 20
                    secondaryContainer = c(AR.color.system_accent2_700), // 30
                    onSecondaryContainer = c(AR.color.system_accent2_100), // 90
                    error = 0xFFF2B8B5.toInt(),
                )
            } else {
                UiColors(
                    dark = false,
                    surfaceContainer = blend(c(AR.color.system_neutral1_50), c(AR.color.system_neutral1_100), 0.2f), // 94
                    surfaceContainerHighest = c(AR.color.system_neutral1_100), // 90
                    onSurface = c(AR.color.system_neutral1_900), // 10
                    onSurfaceVariant = c(AR.color.system_neutral2_700), // 30
                    outline = c(AR.color.system_neutral2_500), // 50
                    outlineVariant = c(AR.color.system_neutral2_200), // 80
                    primary = c(AR.color.system_accent1_600), // 40
                    onPrimary = c(AR.color.system_accent1_0), // 100
                    secondaryContainer = c(AR.color.system_accent2_100), // 90
                    onSecondaryContainer = c(AR.color.system_accent2_900), // 10
                    error = 0xFFB3261E.toInt(),
                )
            }
        }

        private fun withAlpha(color: Int, alpha: Float) =
            (color and 0xFFFFFF) or ((alpha * 255).roundToInt() shl 24)

        private fun blend(a: Int, b: Int, t: Float): Int {
            fun mix(x: Int, y: Int) = (x + (y - x) * t).roundToInt()
            return Color.rgb(mix(Color.red(a), Color.red(b)), mix(Color.green(a), Color.green(b)), mix(Color.blue(a), Color.blue(b)))
        }
    }
}

/** A corner radius that makes a pill of any shape: drawables cut it to half the height. */
const val PILL_DP = 999

fun Context.dp(value: Int): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).roundToInt()

fun Context.rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radiusDp).toFloat()
}

/** The state layer of [ui] (pressed, hovered, focused) over [content], or over nothing. */
fun Context.ripple(ui: UiColors, radiusDp: Int, content: Drawable? = null): Drawable = RippleDrawable(
    ColorStateList.valueOf(ui.stateLayer),
    content,
    rounded(Color.WHITE, radiusDp),
)

/** [focused] while the window has focus, else [unfocused]. */
fun windowFocusColors(focused: Int, unfocused: Int) = ColorStateList(
    arrayOf(intArrayOf(AR.attr.state_window_focused), intArrayOf()),
    intArrayOf(focused, unfocused),
)

/** [on] while the view is in [state] (such as [AR.attr.state_activated]), else [off]. */
fun stateDrawable(state: Int, on: Drawable, off: Drawable? = null) = StateListDrawable().apply {
    addState(intArrayOf(state), on)
    addState(intArrayOf(), off)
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

val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

/** Material 3 button styles: filled for the main action of a panel, tonal for the others. */
enum class ButtonStyle { FILLED, TONAL }

/** A pill button in the colors of [ui]. */
fun Context.button(text: String, ui: UiColors, style: ButtonStyle = ButtonStyle.TONAL, onClick: () -> Unit) =
    Button(this).apply {
        this.text = text
        isAllCaps = false
        typeface = MEDIUM
        textSize = 14f
        stateListAnimator = null
        minHeight = dp(36)
        minimumHeight = dp(36)
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(16), 0, dp(16), 0)
        setButtonColors(ui, style)
        setOnClickListener { onClick() }
    }

fun Button.setButtonColors(ui: UiColors, style: ButtonStyle) {
    val (bg, fg) = when (style) {
        ButtonStyle.FILLED -> ui.primary to ui.onPrimary
        ButtonStyle.TONAL -> ui.secondaryContainer to ui.onSecondaryContainer
    }
    background = context.ripple(ui, PILL_DP, context.rounded(bg, PILL_DP))
    setTextColor(fg)
}

/** A row with [main] taking the free width and [button] on the right. */
fun LinearLayout.withButton(main: View, button: View) = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    addView(main, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    addView(
        button,
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = context.dp(8)
        },
    )
}

/** Layout params in a vertical panel: full width, [topDp] below the view before it. */
fun LinearLayout.below(topDp: Int, height: Int = LinearLayout.LayoutParams.WRAP_CONTENT, weight: Float = 0f) =
    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, height, weight).apply { topMargin = context.dp(topDp) }

/** A thin line across a vertical panel, [topDp] below the view before it. */
fun LinearLayout.addDivider(ui: UiColors, topDp: Int) =
    addView(View(context).apply { setBackgroundColor(ui.outlineVariant) }, below(topDp, height = context.dp(1)))

/** Scrolls the parents so that all of this view can be seen. */
fun View.scrollIntoView() {
    requestRectangleOnScreen(Rect(0, 0, width, height))
}

/** The look of the hosts and settings panels. */
fun LinearLayout.panelStyle(ui: UiColors) {
    orientation = LinearLayout.VERTICAL
    background = context.rounded(ui.surfaceContainer, 20)
    elevation = context.dp(6).toFloat()
    val pad = context.dp(16)
    setPadding(pad, pad, pad, pad)
}

fun Context.appVersion(): String = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
