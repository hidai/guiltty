package io.github.hidai.guiltty

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle

/**
 * The terminal font: Noto Sans Mono, the same default as the ChromeOS Terminal.
 * Characters it does not have (Japanese and many symbols) come from the system fonts,
 * so Japanese uses Noto Sans CJK JP.
 */
object TerminalFont {
    /**
     * Regular, bold, italic, bold italic. Italic is slanted by Android (the font has none).
     * [App.typefaces] keeps one copy for all windows.
     */
    fun load(context: Context): Array<Typeface> {
        val assets = context.assets
        // Static instances made by tools/make-fonts.sh.
        fun font(name: String, weight: Int) = Font.Builder(assets, "fonts/NotoSansMono-$name.ttf")
            .setWeight(weight)
            .build()

        val family = FontFamily.Builder(font("Regular", FontStyle.FONT_WEIGHT_NORMAL))
            .addFont(font("Bold", FontStyle.FONT_WEIGHT_BOLD))
            .build()

        fun typeface(weight: Int) = Typeface.CustomFallbackBuilder(family)
            .setSystemFallback("sans-serif")
            .setStyle(FontStyle(weight, FontStyle.FONT_SLANT_UPRIGHT))
            .build()

        val regular = typeface(FontStyle.FONT_WEIGHT_NORMAL)
        val bold = typeface(FontStyle.FONT_WEIGHT_BOLD)
        return arrayOf(
            regular,
            bold,
            Typeface.create(regular, Typeface.ITALIC),
            Typeface.create(bold, Typeface.BOLD_ITALIC),
        )
    }
}
