package io.github.hidai.guiltty

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Draws box drawing (U+2500..257F), block elements (U+2580..259F), braille (U+2800..28FF)
 * and Powerline arrows (U+E0B0..E0B3) without a font, so that lines join across cells
 * with no gaps, whatever the font is.
 */
class BoxDrawing {
    private val fill = Paint().apply { style = Paint.Style.FILL }
    private val smooth = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val path = Path()
    private val rect = RectF()

    /** Width of a light line in pixels. Set from the font size. */
    var light = 1
        set(value) {
            field = value
            stroke.strokeWidth = value.toFloat()
        }

    fun supports(cp: Int): Boolean =
        cp in 0x2500..0x259F || cp in 0x2800..0x28FF || cp in 0xE0B0..0xE0B3

    /** Draws [cp] in the cell at ([left], [top]) of size [w] x [h]. */
    fun draw(canvas: Canvas, cp: Int, left: Float, top: Float, w: Float, h: Float, color: Int) {
        fill.color = color
        smooth.color = color
        stroke.color = color
        when (cp) {
            in 0x2500..0x257F -> box(canvas, cp, left, top, w, h)
            in 0x2580..0x259F -> block(canvas, cp, left, top, w, h)
            in 0x2800..0x28FF -> braille(canvas, cp - 0x2800, left, top, w, h)
            else -> powerline(canvas, cp, left, top, w, h)
        }
    }

    // ---- Box drawing ---------------------------------------------------------------------

    private fun box(canvas: Canvas, cp: Int, l: Float, t: Float, w: Float, h: Float) {
        // In the dash pairs, the odd codepoint is the heavy one.
        val dash = if (cp and 1 == 1) HEAVY else LIGHT
        when (cp) {
            0x2504, 0x2505 -> dashH(canvas, l, t, w, h, 3, dash)
            0x2506, 0x2507 -> dashV(canvas, l, t, w, h, 3, dash)
            0x2508, 0x2509 -> dashH(canvas, l, t, w, h, 4, dash)
            0x250A, 0x250B -> dashV(canvas, l, t, w, h, 4, dash)
            0x254C, 0x254D -> dashH(canvas, l, t, w, h, 2, dash)
            0x254E, 0x254F -> dashV(canvas, l, t, w, h, 2, dash)
            in 0x256D..0x2570 -> arc(canvas, cp, l, t, w, h)
            in 0x2571..0x2573 -> diagonal(canvas, cp, l, t, w, h)
            else -> {
                val spec = LINES[cp - 0x2500]
                lines(canvas, l, t, w, h, spec[0] - '0', spec[1] - '0', spec[2] - '0', spec[3] - '0')
            }
        }
    }

    private fun thickness(weight: Int) = when (weight) {
        LIGHT -> light
        HEAVY -> light * 2
        DOUBLE -> light * 3
        else -> 0
    }

    /** Top edge of a line of [th] pixels centered on [c]. */
    private fun start(c: Float, th: Int) = c - floor(th / 2f)

    /** Arms from the center to the edges. Each arm is NONE, LIGHT, HEAVY or DOUBLE. */
    private fun lines(canvas: Canvas, l: Float, t: Float, w: Float, h: Float, up: Int, right: Int, down: Int, left: Int) {
        val cx = l + floor(w / 2)
        val cy = t + floor(h / 2)
        // Width of the crossing line at the center. Arms stop at its far edge, so joints
        // are filled and nothing sticks out.
        val vJoin = max(thickness(up), thickness(down))
        val hJoin = max(thickness(left), thickness(right))
        hArm(canvas, left, l, joinEnd(cx, vJoin, left), cy)
        hArm(canvas, right, joinStart(cx, vJoin, right), l + w, cy)
        vArm(canvas, up, t, joinEnd(cy, hJoin, up), cx)
        vArm(canvas, down, joinStart(cy, hJoin, down), t + h, cx)
    }

    private fun joinSpan(join: Int, weight: Int) = if (join > 0) join else thickness(weight)

    private fun joinStart(c: Float, join: Int, weight: Int) = start(c, joinSpan(join, weight))

    private fun joinEnd(c: Float, join: Int, weight: Int) = joinStart(c, join, weight) + joinSpan(join, weight)

    /** A horizontal line of [th] pixels centered on [cy]. */
    private fun hBar(canvas: Canvas, x0: Float, x1: Float, cy: Float, th: Int) {
        val y = start(cy, th)
        canvas.drawRect(x0, y, x1, y + th, fill)
    }

    /** A vertical line of [th] pixels centered on [cx]. */
    private fun vBar(canvas: Canvas, y0: Float, y1: Float, cx: Float, th: Int) {
        val x = start(cx, th)
        canvas.drawRect(x, y0, x + th, y1, fill)
    }

    private fun hArm(canvas: Canvas, weight: Int, x0: Float, x1: Float, cy: Float) {
        if (weight == DOUBLE) {
            hBar(canvas, x0, x1, cy - light, light)
            hBar(canvas, x0, x1, cy + light, light)
        } else {
            hBar(canvas, x0, x1, cy, thickness(weight))
        }
    }

    private fun vArm(canvas: Canvas, weight: Int, y0: Float, y1: Float, cx: Float) {
        if (weight == DOUBLE) {
            vBar(canvas, y0, y1, cx - light, light)
            vBar(canvas, y0, y1, cx + light, light)
        } else {
            vBar(canvas, y0, y1, cx, thickness(weight))
        }
    }

    /** Gap after each of the [n] dashes in a length of [len]. */
    private fun dashGap(len: Float, n: Int) = max(1f, (len / n * 0.35f).roundToInt().toFloat())

    private fun dashH(canvas: Canvas, l: Float, t: Float, w: Float, h: Float, n: Int, weight: Int) {
        val seg = w / n
        val gap = dashGap(w, n)
        for (i in 0 until n) hBar(canvas, l + i * seg, l + (i + 1) * seg - gap, t + floor(h / 2), thickness(weight))
    }

    private fun dashV(canvas: Canvas, l: Float, t: Float, w: Float, h: Float, n: Int, weight: Int) {
        val seg = h / n
        val gap = dashGap(h, n)
        for (i in 0 until n) vBar(canvas, t + i * seg, t + (i + 1) * seg - gap, l + floor(w / 2), thickness(weight))
    }

    /** Rounded corners: ╭ ╮ ╯ ╰. */
    private fun arc(canvas: Canvas, cp: Int, l: Float, t: Float, w: Float, h: Float) {
        // Center of the stroke, so it lines up with straight light lines.
        val cx = start(l + floor(w / 2), light) + light / 2f
        val cy = start(t + floor(h / 2), light) + light / 2f
        val r = w / 2
        // Directions of the two arms: right (+1) or left (-1), down (+1) or up (-1).
        val dx = if (cp == 0x256D || cp == 0x2570) 1 else -1
        val dy = if (cp <= 0x256E) 1 else -1
        val arcX = cx + dx * r
        val arcY = cy + dy * r
        path.reset()
        path.moveTo(cx, if (dy > 0) t + h else t)
        rect.set(arcX - r, arcY - r, arcX + r, arcY + r)
        // arcTo also draws the straight part from the cell edge to the arc.
        path.arcTo(rect, if (dx > 0) 180f else 0f, 90f * dx * dy)
        path.lineTo(if (dx > 0) l + w else l, cy)
        canvas.drawPath(path, stroke)
    }

    /** ╱ ╲ ╳ */
    private fun diagonal(canvas: Canvas, cp: Int, l: Float, t: Float, w: Float, h: Float) {
        if (cp != 0x2572) canvas.drawLine(l, t + h, l + w, t, stroke)
        if (cp != 0x2571) canvas.drawLine(l, t, l + w, t + h, stroke)
    }

    // ---- Block elements ------------------------------------------------------------------

    private fun block(canvas: Canvas, cp: Int, l: Float, t: Float, w: Float, h: Float) {
        fun rect(x0: Float, y0: Float, x1: Float, y1: Float) =
            canvas.drawRect(l + w * x0, t + h * y0, l + w * x1, t + h * y1, fill)

        when (cp) {
            0x2580 -> rect(0f, 0f, 1f, 0.5f)
            in 0x2581..0x2588 -> rect(0f, 1f - (cp - 0x2580) / 8f, 1f, 1f) // lower n/8
            in 0x2589..0x258F -> rect(0f, 0f, (0x2590 - cp) / 8f, 1f) // left n/8
            0x2590 -> rect(0.5f, 0f, 1f, 1f)
            in 0x2591..0x2593 -> { // shades: 25%, 50%, 75%
                fill.alpha = (cp - 0x2590) * 64
                rect(0f, 0f, 1f, 1f)
            }
            0x2594 -> rect(0f, 0f, 1f, 1 / 8f)
            0x2595 -> rect(7 / 8f, 0f, 1f, 1f)
            else -> { // quadrants U+2596..259F
                val q = QUADRANTS[cp - 0x2596]
                if (q and UL != 0) rect(0f, 0f, 0.5f, 0.5f)
                if (q and UR != 0) rect(0.5f, 0f, 1f, 0.5f)
                if (q and LL != 0) rect(0f, 0.5f, 0.5f, 1f)
                if (q and LR != 0) rect(0.5f, 0.5f, 1f, 1f)
            }
        }
    }

    // ---- Braille and Powerline -----------------------------------------------------------

    /** 2 x 4 dots. Bit order from the Unicode standard. */
    private fun braille(canvas: Canvas, bits: Int, l: Float, t: Float, w: Float, h: Float) {
        val radius = max(1f, w / 7)
        for (i in 0 until 8) {
            if (bits and (1 shl i) == 0) continue
            val (col, row) = BRAILLE_DOTS[i]
            canvas.drawCircle(l + w * (1 + 2 * col) / 4, t + h * (1 + 2 * row) / 8, radius, smooth)
        }
    }

    /** E0B0 / E0B2: solid triangles pointing right / left. E0B1 / E0B3: their outlines. */
    private fun powerline(canvas: Canvas, cp: Int, l: Float, t: Float, w: Float, h: Float) {
        val (base, tip) = if (cp <= 0xE0B1) l to l + w else l + w to l
        path.reset()
        path.moveTo(base, t)
        path.lineTo(tip, t + h / 2)
        path.lineTo(base, t + h)
        if (cp % 2 == 0) {
            path.close()
            canvas.drawPath(path, smooth)
        } else {
            canvas.drawPath(path, stroke)
        }
    }

    companion object {
        private const val LIGHT = 1
        private const val HEAVY = 2
        private const val DOUBLE = 3

        /**
         * Arms of U+2500..257F as "up right down left": 0 none, 1 light, 2 heavy, 3 double.
         * Dashes, arcs and diagonals are drawn by other code; their entries are not used.
         */
        private val LINES = arrayOf(
            // 2500
            "0101", "0202", "1010", "2020", "0000", "0000", "0000", "0000",
            "0000", "0000", "0000", "0000", "0110", "0210", "0120", "0220",
            // 2510
            "0011", "0012", "0021", "0022", "1100", "1200", "2100", "2200",
            "1001", "1002", "2001", "2002", "1110", "1210", "2110", "1120",
            // 2520
            "2120", "2210", "1220", "2220", "1011", "1012", "2011", "1021",
            "2021", "2012", "1022", "2022", "0111", "0112", "0211", "0212",
            // 2530
            "0121", "0122", "0221", "0222", "1101", "1102", "1201", "1202",
            "2101", "2102", "2201", "2202", "1111", "1112", "1211", "1212",
            // 2540
            "2111", "1121", "2121", "2112", "2211", "1122", "1221", "2212",
            "1222", "2122", "2221", "2222", "0000", "0000", "0000", "0000",
            // 2550
            "0303", "3030", "0310", "0130", "0330", "0013", "0031", "0033",
            "1300", "3100", "3300", "1003", "3001", "3003", "1310", "3130",
            // 2560
            "3330", "1013", "3031", "3033", "0313", "0131", "0333", "1303",
            "3101", "3303", "1313", "3131", "3333", "0000", "0000", "0000",
            // 2570
            "0000", "0000", "0000", "0000", "0001", "1000", "0100", "0010",
            "0002", "2000", "0200", "0020", "0201", "1020", "0102", "2010",
        )

        private const val UL = 1
        private const val UR = 2
        private const val LL = 4
        private const val LR = 8

        /** U+2596..259F */
        private val QUADRANTS = intArrayOf(
            LL, LR, UL, UL or LL or LR, UL or LR, UL or UR or LL, UL or UR or LR, UR, UR or LL, UR or LL or LR,
        )

        /** (column, row) of braille dots 1..8. */
        private val BRAILLE_DOTS = arrayOf(0 to 0, 0 to 1, 0 to 2, 1 to 0, 1 to 1, 1 to 2, 0 to 3, 1 to 3)
    }
}
