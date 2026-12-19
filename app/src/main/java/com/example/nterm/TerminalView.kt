package com.example.nterm

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.net.Uri
import android.os.SystemClock
import android.text.InputType
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.SparseBooleanArray
import android.util.TypedValue
import android.view.ContextMenu
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import com.example.nterm.Snapshot.CELL_BOLD
import com.example.nterm.Snapshot.CELL_ITALIC
import com.example.nterm.Snapshot.CELL_LEN
import com.example.nterm.Snapshot.CELL_SPACER
import com.example.nterm.Snapshot.CELL_STRIKE
import com.example.nterm.Snapshot.CELL_UNDERLINE
import com.example.nterm.Snapshot.CELL_WIDE
import com.example.nterm.Snapshot.C_BG
import com.example.nterm.Snapshot.C_FG
import com.example.nterm.Snapshot.C_FLAGS
import com.example.nterm.Snapshot.HEADER_LEN
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Draws a [Session] and turns keyboard, IME and mouse input into bytes for it. */
class TerminalView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var session: Session? = null
        set(value) {
            field = value
            hoverCell = null
            hoverLink = null
            invalidate()
        }

    /** Open the hosts panel for a new tab: Ctrl+Shift+T or O, or Enter / click when there is no session. */
    var onHostsRequest: (() -> Unit)? = null

    /** Ctrl+Shift+N. */
    var onNewWindowRequest: (() -> Unit)? = null

    /** Ctrl+Shift+W. */
    var onCloseTabRequest: (() -> Unit)? = null

    /** Ctrl+Shift+PageUp (-1) / Ctrl+Shift+PageDown (+1). */
    var onSwitchTabRequest: ((Int) -> Unit)? = null

    /**
     * The grid that fits the view changed: columns, rows, cell width and height in pixels.
     * Every session of the window must get the new size, not only the one shown.
     */
    var onGridSizeChanged: ((Int, Int, Int, Int) -> Unit)? = null

    /** Enter after the connection was closed. */
    var onReconnectRequest: (() -> Unit)? = null

    /** "Settings…" in the context menu. */
    var onSettingsRequest: (() -> Unit)? = null

    private val imm = context.getSystemService(InputMethodManager::class.java)
    private val clipboard = context.getSystemService(ClipboardManager::class.java)

    /**
     * The font size from the settings. A new value also resets this window's own size,
     * which Ctrl+= / Ctrl+- change and Ctrl+0 resets.
     */
    var defaultFontSp = Settings.DEFAULT_FONT_SIZE
        set(value) {
            if (value == field) return
            field = value
            setFontSize(value)
        }

    /** Row height in percent of the font's line height, from the settings. */
    var lineSpacing = Settings.DEFAULT_LINE_SPACING
        set(value) {
            if (value == field) return
            field = value
            applyFont()
        }

    // Font and cell metrics.
    private var fontSp = defaultFontSp
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint()
    private val typefaces = (context.applicationContext as App).typefaces

    /** The regular terminal font, for the app's own UI. */
    val regularTypeface: Typeface get() = typefaces[0]
    private val boxDrawing = BoxDrawing()
    private var cellW = 1f
    var cellH = 1f
        private set
    private var baseline = 0f

    /** Codepoints whose glyph is exactly one cell wide in the main font, by codepoint. */
    private val fitsCell = SparseBooleanArray()

    // Last snapshot.
    private var buf = IntArray(0)
    private var cols = 0
    private var rows = 0
    private var cursorCol = 0
    private var cursorRow = -1
    var modes = 0
        private set
    private var lastCols = 0
    private var lastRows = 0

    // IME state.
    private var preedit = ""
    private var preeditCaret = 0
    private var cursorUpdateMode = 0

    private val runText = StringBuilder()
    private val glyphChars = CharArray(2)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        applyFont()
    }

    // ---- Font ----------------------------------------------------------------------------

    private fun applyFont() {
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fontSp.toFloat(), resources.displayMetrics)
        paint.typeface = typefaces[0]
        cellW = ceil(paint.measureText("M"))
        val fm = paint.fontMetrics
        val natural = ceil(fm.descent - fm.ascent)
        cellH = (natural * lineSpacing / 100f).roundToInt().coerceAtLeast(1).toFloat()
        // Add or take away the same space above and below the text.
        baseline = -fm.ascent + ((cellH - natural) / 2).roundToInt()
        boxDrawing.light = (paint.textSize / 14f).roundToInt().coerceAtLeast(1)
        fitsCell.clear()
        updateGridSize()
        invalidate()
    }

    private fun setFontSize(sp: Int) {
        val size = sp.coerceIn(Settings.FONT_SIZES)
        if (size == fontSp) return
        fontSp = size
        applyFont()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        updateGridSize()
    }

    private fun updateGridSize() {
        if (width == 0 || height == 0) return
        val (c, r) = gridSize()
        if (c == lastCols && r == lastRows) return
        lastCols = c
        lastRows = r
        onGridSizeChanged?.invoke(c, r, cellW.toInt(), cellH.toInt())
    }

    /** Grid size that fits the view now, for starting a new session. */
    fun gridSize(): Pair<Int, Int> {
        val c = ((width - paddingLeft - paddingRight) / cellW).toInt().coerceAtLeast(1)
        val r = ((height - paddingTop - paddingBottom) / cellH).toInt().coerceAtLeast(1)
        return c to r
    }

    // ---- Drawing -------------------------------------------------------------------------

    override fun onDraw(canvas: Canvas) {
        val s = session
        if (s == null) {
            canvas.drawColor(DEFAULT_BG)
            drawConnectHint(canvas)
            return
        }
        val need = s.snapshot(buf)
        if (need > buf.size) {
            buf = IntArray(need)
            s.snapshot(buf)
        }
        if (need < HEADER_LEN) return

        cols = buf[Snapshot.H_COLS]
        rows = buf[Snapshot.H_ROWS]
        modes = buf[Snapshot.H_MODES]
        val oldCursorCol = cursorCol
        val oldCursorRow = cursorRow
        cursorCol = buf[Snapshot.H_CURSOR_COL]
        cursorRow = buf[Snapshot.H_CURSOR_ROW]
        canvas.drawColor(buf[Snapshot.H_DEFAULT_BG])
        // The text under the pointer may have changed.
        hoverLink = hoverCell?.let { linkAt(it) }

        drawBackgrounds(canvas)
        drawText(canvas)
        drawHoverLink(canvas)
        if (preedit.isNotEmpty()) drawPreedit(canvas) else drawCursor(canvas)
        drawNotice(canvas)

        if (cursorCol != oldCursorCol || cursorRow != oldCursorRow) maybeSendCursorAnchor()
    }

    private fun drawConnectHint(canvas: Canvas) {
        val text = "Press Enter to choose a host"
        setStyle(DEFAULT_FG, 0)
        val x = (width - paint.measureText(text)) / 2
        canvas.drawText(text, x, height / 2f, paint)
    }

    private fun cellIndex(col: Int, row: Int) = HEADER_LEN + (row * cols + col) * CELL_LEN

    private fun x(col: Int) = paddingLeft + col * cellW
    private fun y(row: Int) = paddingTop + row * cellH

    private fun drawBackgrounds(canvas: Canvas) {
        val defaultBg = buf[Snapshot.H_DEFAULT_BG]
        for (row in 0 until rows) {
            var col = 0
            while (col < cols) {
                val bg = buf[cellIndex(col, row) + C_BG]
                var end = col + 1
                while (end < cols && buf[cellIndex(end, row) + C_BG] == bg) end++
                if (bg != defaultBg) {
                    fillPaint.color = bg
                    canvas.drawRect(floor(x(col)), y(row), ceil(x(end)), y(row + 1), fillPaint)
                }
                col = end
            }
        }
    }

    /**
     * Draws text in runs of cells with the same style. Characters that do not fit one cell
     * in the main font (CJK, emoji, fallback glyphs) are drawn one by one and fitted into
     * their cells, so columns never shift.
     */
    private fun drawText(canvas: Canvas) {
        for (row in 0 until rows) {
            val baseY = y(row) + baseline
            var col = 0
            while (col < cols) {
                val i = cellIndex(col, row)
                val cp = buf[i]
                val flags = buf[i + C_FLAGS]
                if (flags and CELL_SPACER != 0 || cp == ' '.code || cp == 0) {
                    col++
                    continue
                }
                val fg = buf[i + C_FG]
                val span = if (flags and CELL_WIDE != 0) 2 else 1
                if (span == 2 || boxDrawing.supports(cp) || !fitsOneCell(cp)) {
                    drawGlyph(canvas, cp, fg, flags, x(col), y(row), span * cellW)
                    col += span
                    continue
                }
                setStyle(fg, flags)
                runText.setLength(0)
                val start = col
                while (col < cols) {
                    val j = cellIndex(col, row)
                    val c = buf[j]
                    if (buf[j + C_FG] != fg || buf[j + C_FLAGS] != flags || boxDrawing.supports(c) || !fitsOneCell(c)) break
                    runText.appendCodePoint(if (c == 0) ' '.code else c)
                    col++
                }
                canvas.drawText(runText, 0, runText.length, x(start), baseY, paint)
            }
        }
    }

    /** Draws one character fitted into [width], or with [BoxDrawing] when it supports it. */
    private fun drawGlyph(canvas: Canvas, cp: Int, fg: Int, flags: Int, left: Float, top: Float, width: Float) {
        if (boxDrawing.supports(cp)) {
            boxDrawing.draw(canvas, cp, left, top, cellW, cellH, fg)
        } else {
            setStyle(fg, flags)
            drawFitted(canvas, cp, left, top + baseline, width)
        }
    }

    /** Underlines the link under the mouse pointer, like gnome-terminal. */
    private fun drawHoverLink(canvas: Canvas) {
        val link = hoverLink ?: return
        val top = baseline + paint.underlinePosition
        val thickness = paint.underlineThickness.coerceAtLeast(1f)
        for (row in link.startRow.coerceAtLeast(0)..link.endRow.coerceAtMost(rows - 1)) {
            val first = if (row == link.startRow) link.startCol else 0
            val last = (if (row == link.endRow) link.endCol else cols - 1).coerceAtMost(cols - 1)
            for (col in first..last) {
                fillPaint.color = buf[cellIndex(col, row) + C_FG]
                canvas.drawRect(x(col), y(row) + top, x(col + 1), y(row) + top + thickness, fillPaint)
            }
        }
    }

    private fun setStyle(fg: Int, flags: Int) {
        paint.color = fg
        val face = (if (flags and CELL_BOLD != 0) 1 else 0) + (if (flags and CELL_ITALIC != 0) 2 else 0)
        paint.typeface = typefaces[face]
        paint.isUnderlineText = flags and CELL_UNDERLINE != 0
        paint.isStrikeThruText = flags and CELL_STRIKE != 0
    }

    private fun fitsOneCell(cp: Int): Boolean {
        if (cp < 0x80) return true
        val idx = fitsCell.indexOfKey(cp)
        if (idx >= 0) return fitsCell.valueAt(idx)
        val saved = paint.typeface
        paint.typeface = typefaces[0]
        val w = paint.measureText(glyphChars, 0, Character.toChars(cp, glyphChars, 0))
        paint.typeface = saved
        val fits = kotlin.math.abs(w - cellW) < 0.5f
        fitsCell.put(cp, fits)
        return fits
    }

    private fun drawFitted(canvas: Canvas, cp: Int, left: Float, baseY: Float, width: Float) {
        val n = Character.toChars(cp, glyphChars, 0)
        val w = paint.measureText(glyphChars, 0, n)
        if (w > width) {
            // Keep the aspect ratio: a full-width fallback glyph (for example U+25CF from the
            // CJK font) in a one-cell slot must become small, not a tall ellipse.
            val scale = width / w
            val centerY = baseY - baseline + cellH / 2
            canvas.save()
            canvas.scale(scale, scale, left, centerY)
            canvas.drawText(glyphChars, 0, n, left, baseY, paint)
            canvas.restore()
        } else {
            canvas.drawText(glyphChars, 0, n, left + (width - w) / 2, baseY, paint)
        }
    }

    private fun drawCursor(canvas: Canvas) {
        if (cursorRow < 0 || cursorCol >= cols) return
        val i = cellIndex(cursorCol, cursorRow)
        val flags = buf[i + C_FLAGS]
        val wide = flags and CELL_WIDE != 0
        val left = x(cursorCol)
        val right = x(cursorCol + if (wide) 2 else 1)
        val top = y(cursorRow)
        val bottom = y(cursorRow + 1)
        fillPaint.color = buf[i + C_FG]
        // hasFocus() stays true when another window takes the keyboard.
        if (!hasFocus() || !hasWindowFocus()) {
            fillPaint.style = Paint.Style.STROKE
            fillPaint.strokeWidth = 1f
            canvas.drawRect(left + 0.5f, top + 0.5f, right - 0.5f, bottom - 0.5f, fillPaint)
            fillPaint.style = Paint.Style.FILL
            return
        }
        when (buf[Snapshot.H_CURSOR_SHAPE]) {
            Snapshot.CURSOR_BEAM -> canvas.drawRect(left, top, left + 2f, bottom, fillPaint)
            Snapshot.CURSOR_UNDERLINE -> canvas.drawRect(left, bottom - 2f, right, bottom, fillPaint)
            else -> {
                canvas.drawRect(left, top, right, bottom, fillPaint)
                val cp = buf[i]
                if (cp != 0 && cp != ' '.code) drawGlyph(canvas, cp, buf[i + C_BG], flags, left, top, right - left)
            }
        }
    }

    /** Preedit is drawn over the grid at the cursor, like gnome-terminal. */
    private fun drawPreedit(canvas: Canvas) {
        val top = y(preeditOrigin().second)
        setStyle(DEFAULT_FG, CELL_UNDERLINE)
        fillPaint.color = buf[Snapshot.H_DEFAULT_BG]
        val caretX = x(
            layoutPreedit { _, cp, col, span ->
                canvas.drawRect(x(col), top, x(col + span), top + cellH, fillPaint)
                drawFitted(canvas, cp, x(col), top + baseline, span * cellW)
            },
        )
        fillPaint.color = DEFAULT_FG
        canvas.drawRect(caretX, top, caretX + 2f, top + cellH, fillPaint)
    }

    private fun preeditOrigin(): Pair<Int, Int> =
        if (cursorRow >= 0) cursorCol to cursorRow else 0 to (rows - 1).coerceAtLeast(0)

    /**
     * Places the preedit in cells from [preeditOrigin]. Calls [onChar] with the char index,
     * codepoint, first column and number of cells of each character. Returns the caret column.
     */
    private inline fun layoutPreedit(onChar: (index: Int, cp: Int, col: Int, span: Int) -> Unit): Int {
        var col = preeditOrigin().first
        var caretCol = col
        var index = 0
        while (index < preedit.length) {
            val cp = preedit.codePointAt(index)
            val span = cellsOf(cp)
            onChar(index, cp, col, span)
            index += Character.charCount(cp)
            col += span
            if (index <= preeditCaret) caretCol = col
        }
        return caretCol
    }

    // ---- IME -----------------------------------------------------------------------------

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // Not TYPE_NULL: that turns off composition, so Japanese input would not work.
        // No VISIBLE_PASSWORD variation either: Japanese IMEs switch to Latin input with it.
        // M0: check if NO_SUGGESTIONS keeps Japanese conversion working, then decide.
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            (if (IME_NO_SUGGESTIONS) InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS else 0)
        // Passwords are typed in the terminal (ssh, sudo): the IME must not learn from it.
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_ENTER_ACTION or
            EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        return TermInputConnection(this)
    }

    fun setPreedit(text: String, caret: Int) {
        if (text == preedit && caret == preeditCaret) return
        preedit = text
        preeditCaret = caret
        invalidate()
        maybeSendCursorAnchor()
    }

    /** Drops the text the IME is composing, for example when another tab is shown. */
    fun cancelComposition() {
        if (preedit.isEmpty()) return
        preedit = ""
        preeditCaret = 0
        imm.restartInput(this)
        invalidate()
    }

    fun resetImeSelection() {
        imm.updateSelection(this, 0, 0, -1, -1)
    }

    fun onRequestCursorUpdates(mode: Int) {
        cursorUpdateMode = mode
        if (mode and InputConnection.CURSOR_UPDATE_IMMEDIATE != 0) sendCursorAnchor()
    }

    private fun maybeSendCursorAnchor() {
        if (cursorUpdateMode and InputConnection.CURSOR_UPDATE_MONITOR != 0) sendCursorAnchor()
    }

    /** Tells the IME where the cursor is, so the candidate window opens next to it. */
    private fun sendCursorAnchor() {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val matrix = Matrix().apply { setTranslate(loc[0].toFloat(), loc[1].toFloat()) }
        val top = y(preeditOrigin().second)
        val bottom = top + cellH
        val b = CursorAnchorInfo.Builder()
            .setMatrix(matrix)
            .setSelectionRange(preeditCaret, preeditCaret)
        if (preedit.isNotEmpty()) b.setComposingText(0, preedit)
        val caretX = x(
            layoutPreedit { index, cp, col, span ->
                for (k in 0 until Character.charCount(cp)) {
                    b.addCharacterBounds(index + k, x(col), top, x(col + span), bottom, CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION)
                }
            },
        )
        b.setInsertionMarkerLocation(caretX, top, top + baseline, bottom, CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION)
        imm.updateCursorAnchorInfo(this, b.build())
    }

    // ---- Keyboard ------------------------------------------------------------------------

    fun sendText(text: String) {
        val s = session ?: return
        s.selectClear()
        s.write(text.replace("\r\n", "\r").replace('\n', '\r').toByteArray(Charsets.UTF_8))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleShortcut(keyCode, event)) return true
        val s = session
        if (s == null) {
            if (keyCode != KeyEvent.KEYCODE_ENTER) return super.onKeyDown(keyCode, event)
            onHostsRequest?.invoke()
            return true
        }
        if (s.isClosed) {
            if (keyCode == KeyEvent.KEYCODE_ENTER) onReconnectRequest?.invoke()
            return true
        }
        val bytes = KeyEncoder.encode(event, modes and Snapshot.MODE_APP_CURSOR != 0)
            ?: return super.onKeyDown(keyCode, event)
        s.selectClear()
        s.write(bytes)
        return true
    }

    /** gnome-terminal style shortcuts. See docs/DESIGN.md. */
    private fun handleShortcut(keyCode: Int, e: KeyEvent): Boolean {
        if (e.isCtrlPressed && e.isShiftPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_V -> paste()
                KeyEvent.KEYCODE_C -> copySelection()
                KeyEvent.KEYCODE_O, KeyEvent.KEYCODE_T -> onHostsRequest?.invoke()
                KeyEvent.KEYCODE_N -> onNewWindowRequest?.invoke()
                KeyEvent.KEYCODE_W -> onCloseTabRequest?.invoke()
                KeyEvent.KEYCODE_PAGE_UP -> onSwitchTabRequest?.invoke(-1)
                KeyEvent.KEYCODE_PAGE_DOWN -> onSwitchTabRequest?.invoke(1)
                else -> return false
            }
            return true
        }
        if (e.isCtrlPressed && !e.isAltPressed) {
            setFontSize(Settings.fontSizeForKey(keyCode, fontSp, defaultFontSp) ?: return false)
            return true
        }
        val s = session ?: return false
        if (e.isShiftPressed && !e.isCtrlPressed && !e.isAltPressed) {
            when (keyCode) {
                KeyEvent.KEYCODE_PAGE_UP -> s.scroll(rows - 1)
                KeyEvent.KEYCODE_PAGE_DOWN -> s.scroll(-(rows - 1))
                else -> return false
            }
            return true
        }
        return false
    }

    private fun paste() {
        val clip = clipboard.primaryClip ?: return
        if (clip.itemCount == 0) return
        pasteText(clip.getItemAt(0).coerceToText(context).toString())
    }

    private fun pasteText(text: String) {
        if (text.isEmpty()) return
        if (modes and Snapshot.MODE_BRACKETED_PASTE != 0) {
            // Remove the end marker from the text, so pasted text cannot end the paste early.
            sendText("\u001b[200~" + text.replace("\u001b[201~", "") + "\u001b[201~")
        } else {
            sendText(text)
        }
    }

    // ---- Mouse and touch -----------------------------------------------------------------

    private val pointer = PointerInput(this)

    /** Last text selected with the mouse, for middle-click paste (like X11 PRIMARY). */
    var primarySelection = ""

    /** From the settings: text selected with the mouse is also copied to the clipboard. */
    var copyOnSelect = false

    /** A cell under the pointer. [above] / [below]: the pointer is outside the grid. */
    data class Cell(val col: Int, val row: Int, val right: Boolean, val above: Boolean, val below: Boolean) {
        fun sameCell(o: Cell?) = o != null && o.col == col && o.row == row
    }

    fun cellAt(x: Float, y: Float): Cell {
        val fx = (x - paddingLeft) / cellW
        val fy = (y - paddingTop) / cellH
        val col = fx.toInt().coerceIn(0, (cols - 1).coerceAtLeast(0))
        val row = fy.toInt().coerceIn(0, (rows - 1).coerceAtLeast(0))
        return Cell(col, row, fx - fx.toInt() >= 0.5f || fx >= cols, fy < 0, fy >= rows)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        pointer.onGenericMotionEvent(event) || super.onGenericMotionEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (session == null) {
            if (event.actionMasked == MotionEvent.ACTION_UP) onHostsRequest?.invoke()
            return true
        }
        return pointer.onTouchEvent(event)
    }

    fun onTap() {
        requestFocus()
        imm.showSoftInput(this, 0)
        performClick()
    }

    override fun onResolvePointerIcon(event: MotionEvent, pointerIndex: Int): PointerIcon {
        val cell = cellAt(event.x, event.y)
        val type = when {
            hoverLink?.contains(cell.col, cell.row) == true -> PointerIcon.TYPE_HAND
            pointer.shouldReport(event) -> PointerIcon.TYPE_ARROW
            else -> PointerIcon.TYPE_TEXT
        }
        return PointerIcon.getSystemIcon(context, type)
    }

    // ---- Links ---------------------------------------------------------------------------

    // The mouse pointer cell while it hovers over the view, and the link there.
    private var hoverCell: Cell? = null
    private var hoverLink: Link? = null

    override fun onHoverEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val cell = cellAt(event.x, event.y)
                if (!cell.sameCell(hoverCell)) setHover(cell)
            }
            MotionEvent.ACTION_HOVER_EXIT -> setHover(null)
        }
        return super.onHoverEvent(event)
    }

    private fun setHover(cell: Cell?) {
        hoverCell = cell
        val link = cell?.let { linkAt(it) }
        if (link != hoverLink) {
            hoverLink = link
            invalidate()
        }
    }

    fun linkAt(cell: Cell): Link? =
        if (cell.above || cell.below) null else session?.linkAt(cell.col, cell.row)

    fun openLink(uri: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            showNotice("No app to open link")
        }
    }

    // ---- Clipboard and menu --------------------------------------------------------------

    fun copySelection() {
        copyToClipboard(session?.selectionText().orEmpty())
    }

    fun copyToClipboard(text: String, notice: String = "Copied") {
        if (text.isEmpty()) return
        clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
        showNotice(notice)
    }

    // ---- Notice: short text in the bottom-right corner that fades out --------------------

    private var notice = ""
    private var noticeUntil = 0L
    private val noticePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }

    fun showNotice(text: String) {
        notice = text
        noticeUntil = SystemClock.uptimeMillis() + NOTICE_MS
        invalidate()
    }

    /**
     * Draws the notice. Without one, it shows where the OSC 8 hyperlink under the pointer
     * goes, because its text can say something else.
     */
    private fun drawNotice(canvas: Canvas) {
        val left = noticeUntil - SystemClock.uptimeMillis()
        noticePaint.textSize = paint.textSize * 0.85f
        val pad = noticePaint.textSize * 0.5f
        if (left <= 0) {
            val link = hoverLink?.takeIf { it.explicit } ?: return
            val text = TextUtils.ellipsize(link.uri, noticePaint, width * 0.8f, TextUtils.TruncateAt.MIDDLE)
            drawNoticeBox(canvas, text.toString(), 255, pad)
            return
        }
        val alpha = (left.coerceAtMost(NOTICE_FADE_MS) * 255 / NOTICE_FADE_MS).toInt()
        drawNoticeBox(canvas, notice, alpha, pad)
        // Draw every frame only while it fades out.
        if (left > NOTICE_FADE_MS) postInvalidateDelayed(left - NOTICE_FADE_MS) else postInvalidateOnAnimation()
    }

    private fun drawNoticeBox(canvas: Canvas, notice: String, alpha: Int, pad: Float) {
        val w = noticePaint.measureText(notice) + pad * 2
        val h = noticePaint.textSize + pad * 2
        val r = width - paddingRight - pad
        val b = height - paddingBottom - pad
        noticePaint.color = DEFAULT_FG
        noticePaint.alpha = alpha * 3 / 4
        canvas.drawRoundRect(r - w, b - h, r, b, pad, pad, noticePaint)
        noticePaint.color = buf[Snapshot.H_DEFAULT_BG]
        noticePaint.alpha = alpha
        canvas.drawText(notice, r - w + pad, b - pad - noticePaint.descent(), noticePaint)
    }

    fun pastePrimary() = pasteText(primarySelection)

    // The link where the context menu was opened.
    private var menuLink: Link? = null

    fun showContextMenuAt(x: Float, y: Float) {
        menuLink = linkAt(cellAt(x, y))
        showContextMenu(x, y)
    }

    override fun onCreateContextMenu(menu: ContextMenu) {
        menuLink?.let { link ->
            menuLink = null
            menu.add("Open link").setOnMenuItemClickListener { openLink(link.uri); true }
            menu.add("Copy link").setOnMenuItemClickListener { copyToClipboard(link.uri); true }
        }
        val hasSelection = session?.selectionText().orEmpty().isNotEmpty()
        menu.add("Copy").setEnabled(hasSelection).setOnMenuItemClickListener { copySelection(); true }
        menu.add("Paste").setOnMenuItemClickListener { paste(); true }
        menu.add("Settings\u2026").setOnMenuItemClickListener { onSettingsRequest?.invoke(); true }
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        invalidate()
    }

    companion object {
        private const val IME_NO_SUGGESTIONS = false

        private const val NOTICE_MS = 1200L
        private const val NOTICE_FADE_MS = 300L

        private const val DEFAULT_FG = UiColors.TEXT
        private const val DEFAULT_BG = UiColors.BACKGROUND

        /** Cells used by a character in the preedit: 2 for East Asian Wide and Fullwidth. */
        private fun cellsOf(cp: Int): Int =
            when (UCharacter.getIntPropertyValue(cp, UProperty.EAST_ASIAN_WIDTH)) {
                UCharacter.EastAsianWidth.WIDE, UCharacter.EastAsianWidth.FULLWIDTH -> 2
                else -> 1
            }
    }
}
