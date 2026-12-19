package io.github.hidai.guiltty

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * Mouse, touchpad and touch screen input for [TerminalView].
 *
 * When the remote program asks for mouse events (vim, tmux with `mouse on`), the mouse is
 * reported to it. Holding Shift always gives local selection instead, like gnome-terminal.
 */
class PointerInput(private val view: TerminalView) {

    // MotionEvent button state from the last event, to find pressed and released buttons.
    private var buttons = 0

    // A press is being reported to the remote side; its release must be reported too.
    private var reporting = false
    private var lastReported: TerminalView.Cell? = null

    private var selecting = false

    // Ctrl+press on a link. It opens on release, unless the pointer moved to another cell.
    private var linkPress: Pair<TerminalView.Cell, Link>? = null
    private var lastSelected: TerminalView.Cell? = null

    // Multi-click detection.
    private var lastPressTime = 0L
    private var lastPressCell: TerminalView.Cell? = null
    private var clickCount = 0

    private var wheelRest = 0f

    // Touch screen drag scrolling.
    private var touchLastY = 0f
    private var touchScrollRest = 0f
    private var touchMoved = false
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop

    fun onTouchEvent(e: MotionEvent): Boolean =
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER && !e.isFromSource(InputDevice.SOURCE_MOUSE)) {
            onFinger(e)
        } else {
            onMouse(e)
        }

    fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (!e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_SCROLL -> {
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (v == 0f) return false
                // A mouse wheel notch is 1.0 (3 lines). Touchpads send small steps, so keep the rest.
                wheelRest += v * LINES_PER_NOTCH
                val lines = wheelRest.toInt()
                if (lines != 0) {
                    wheelRest -= lines
                    wheel(lines, view.cellAt(e.x, e.y), e)
                }
                return true
            }
            MotionEvent.ACTION_HOVER_MOVE -> {
                if (view.modes and Snapshot.MODE_MOUSE_MOTION == 0 || e.shiftPressed) return false
                reportMotion(BUTTON_NONE, view.cellAt(e.x, e.y), e)
                return true
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> return onMouse(e)
        }
        return false
    }

    // ---- Mouse ---------------------------------------------------------------------------

    private fun onMouse(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_CANCEL) {
            buttons = 0
            reporting = false
            selecting = false
            linkPress = null
            return true
        }
        var state = e.buttonState
        // Some touchpads send a tap as DOWN/UP without a button state.
        if (action == MotionEvent.ACTION_DOWN && state == 0) state = MotionEvent.BUTTON_PRIMARY
        if (action == MotionEvent.ACTION_UP) state = 0
        val pressed = state and buttons.inv()
        val released = buttons and state.inv()
        buttons = state

        val cell = view.cellAt(e.x, e.y)
        if (action == MotionEvent.ACTION_DOWN) view.requestFocus()

        for (b in BUTTONS) if (pressed and b != 0) press(b, cell, e)
        if (action == MotionEvent.ACTION_MOVE && buttons != 0) drag(cell, e)
        for (b in BUTTONS) if (released and b != 0) release(b, cell, e)
        return true
    }

    fun shouldReport(e: MotionEvent) = view.modes and Snapshot.MODE_MOUSE != 0 && !e.shiftPressed

    private fun press(button: Int, cell: TerminalView.Cell, e: MotionEvent) {
        val s = view.session ?: return
        val link = if (button == MotionEvent.BUTTON_PRIMARY && e.ctrlPressed && !e.shiftPressed) view.linkAt(cell) else null
        linkPress = link?.let { cell to it }
        // Even when the remote program gets the mouse, Ctrl+click on a link is ours.
        if (link != null && shouldReport(e)) return
        if (shouldReport(e)) {
            reporting = true
            lastReported = cell
            report(code(button), cell, e, press = true)
            return
        }
        when (button) {
            MotionEvent.BUTTON_PRIMARY -> {
                val now = e.eventTime
                clickCount = if (now - lastPressTime < MULTI_CLICK_MS && cell.sameCell(lastPressCell)) {
                    clickCount % 3 + 1
                } else {
                    1
                }
                lastPressTime = now
                lastPressCell = cell
                val kind = when (clickCount) {
                    // Like gnome-terminal: Ctrl+drag selects a block. Ctrl+click without a
                    // drag opens a link.
                    1 -> if (e.ctrlPressed) SelectionKind.BLOCK else SelectionKind.SIMPLE
                    2 -> SelectionKind.WORD
                    else -> SelectionKind.LINE
                }
                s.selectStart(cell.col, cell.row, cell.right, kind)
                selecting = true
                lastSelected = cell
            }
            MotionEvent.BUTTON_TERTIARY -> view.pastePrimary()
            MotionEvent.BUTTON_SECONDARY -> view.showContextMenuAt(e.x, e.y)
        }
    }

    private fun drag(cell: TerminalView.Cell, e: MotionEvent) {
        val s = view.session ?: return
        if (linkPress?.first?.sameCell(cell) == false) linkPress = null
        if (reporting) {
            val m = view.modes
            if (m and (Snapshot.MODE_MOUSE_DRAG or Snapshot.MODE_MOUSE_MOTION) == 0) return
            reportMotion(code(heldButton()), cell, e)
            return
        }
        if (!selecting) return
        // Outside the grid it scrolls on every move; inside, only a new cell or side matters.
        if (cell == lastSelected && !cell.above && !cell.below) return
        lastSelected = cell
        // Dragging above or below the view scrolls, so a selection can go past the screen.
        if (cell.above) s.scroll(1) else if (cell.below) s.scroll(-1)
        s.selectUpdate(cell.col, cell.row, cell.right)
    }

    private fun release(button: Int, cell: TerminalView.Cell, e: MotionEvent) {
        val link = linkPress?.takeIf { button == MotionEvent.BUTTON_PRIMARY }
        if (link != null) {
            linkPress = null
            selecting = false
            view.session?.selectClear()
            view.openLink(link.second.uri)
            return
        }
        if (reporting) {
            report(code(button), cell, e, press = false)
            if (buttons == 0) reporting = false
            return
        }
        if (button == MotionEvent.BUTTON_PRIMARY && selecting) {
            selecting = false
            val text = view.session?.selectionText().orEmpty()
            if (text.isNotEmpty()) {
                view.primarySelection = text
                if (view.copyOnSelect) view.copyToClipboard(text)
            }
        }
    }

    private fun heldButton(): Int = BUTTONS.firstOrNull { buttons and it != 0 } ?: MotionEvent.BUTTON_PRIMARY

    /** [lines] > 0 means up. */
    private fun wheel(lines: Int, cell: TerminalView.Cell, e: MotionEvent) {
        val s = view.session ?: return
        val m = view.modes
        when {
            shouldReport(e) -> {
                val button = if (lines > 0) WHEEL_UP else WHEEL_DOWN
                repeat(abs(lines)) { report(button, cell, e, press = true) }
            }
            // Like gnome-terminal: in full-screen programs (less, vim) the wheel sends arrows.
            m and Snapshot.MODE_ALT_SCREEN != 0 -> {
                val seq = KeyEncoder.cursorKey(if (lines > 0) 'A' else 'B', m and Snapshot.MODE_APP_CURSOR != 0)
                s.write(seq.repeat(abs(lines)).toByteArray())
            }
            else -> s.scroll(lines)
        }
    }

    // ---- Touch screen --------------------------------------------------------------------

    private fun onFinger(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchLastY = e.y
                touchScrollRest = 0f
                touchMoved = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.y - touchLastY
                if (!touchMoved && abs(dy) < touchSlop) {
                    return true
                }
                touchMoved = true
                touchLastY = e.y
                touchScrollRest += dy
                val lines = (touchScrollRest / view.cellH).toInt()
                if (lines != 0) {
                    touchScrollRest -= lines * view.cellH
                    wheel(lines, view.cellAt(e.x, e.y), e)
                }
            }
            MotionEvent.ACTION_UP -> if (!touchMoved) view.onTap()
        }
        return true
    }

    // ---- Mouse reports -------------------------------------------------------------------

    /** Reports motion to [cell] with [button] held, once per cell. */
    private fun reportMotion(button: Int, cell: TerminalView.Cell, e: MotionEvent) {
        if (cell.sameCell(lastReported)) return
        lastReported = cell
        report(button + MOTION, cell, e, press = true)
    }

    /** Sends an xterm mouse report. [code] may include the motion bit; modifiers come from [e]. */
    private fun report(code: Int, cell: TerminalView.Cell, e: MotionEvent, press: Boolean) {
        val s = view.session ?: return
        val button = code + modifiers(e)
        val x = cell.col + 1
        val y = cell.row + 1
        if (view.modes and Snapshot.MODE_SGR_MOUSE != 0) {
            s.write("\u001b[<$button;$x;$y${if (press) 'M' else 'm'}".toByteArray())
            return
        }
        // Old X10 encoding: one byte per value, so it cannot go past column or row 223.
        if (x > 223 || y > 223) return
        val b = if (press) button else (button and (MOD_MASK or MOTION)) or BUTTON_NONE
        s.write(byteArrayOf(0x1b, '['.code.toByte(), 'M'.code.toByte(), (32 + b).toByte(), (32 + x).toByte(), (32 + y).toByte()))
    }

    private fun code(button: Int) = when (button) {
        MotionEvent.BUTTON_TERTIARY -> 1
        MotionEvent.BUTTON_SECONDARY -> 2
        else -> 0
    }

    private fun modifiers(e: MotionEvent): Int =
        (if (e.shiftPressed) 4 else 0) + (if (e.altPressed) 8 else 0) + (if (e.ctrlPressed) 16 else 0)

    companion object {
        private val BUTTONS = intArrayOf(
            MotionEvent.BUTTON_PRIMARY,
            MotionEvent.BUTTON_TERTIARY,
            MotionEvent.BUTTON_SECONDARY,
        )
        private const val BUTTON_NONE = 3
        private const val MOTION = 32
        private const val WHEEL_UP = 64
        private const val WHEEL_DOWN = 65
        private const val MOD_MASK = 4 or 8 or 16
        private const val MULTI_CLICK_MS = 400L
        private const val LINES_PER_NOTCH = 3f
    }
}

private val MotionEvent.shiftPressed get() = metaState and KeyEvent.META_SHIFT_ON != 0
private val MotionEvent.ctrlPressed get() = metaState and KeyEvent.META_CTRL_ON != 0
private val MotionEvent.altPressed get() = metaState and KeyEvent.META_ALT_ON != 0
