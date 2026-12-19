package io.github.hidai.guiltty

import android.text.Editable
import android.text.Selection
import android.view.inputmethod.BaseInputConnection

/**
 * IME connection for the terminal.
 *
 * The editable holds only the text the IME is working on. Composing text is shown as
 * preedit by [TerminalView] and is not sent. Text is sent to the remote side when it is
 * committed, and then the editable is cleared.
 */
class TermInputConnection(private val view: TerminalView) : BaseInputConnection(view, true) {

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        super.setComposingText(text, newCursorPosition)
        updatePreedit()
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        super.setComposingRegion(start, end)
        updatePreedit()
        return true
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        super.commitText(text, newCursorPosition)
        flush()
        return true
    }

    override fun finishComposingText(): Boolean {
        super.finishComposingText()
        flush()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        val e = editable
        if (e == null || e.isEmpty()) {
            // Nothing local to delete: the IME means Backspace / Delete on the remote line.
            view.sendText(KeyEncoder.BACKSPACE.repeat(beforeLength) + KeyEncoder.DELETE.repeat(afterLength))
            return true
        }
        super.deleteSurroundingText(beforeLength, afterLength)
        updatePreedit()
        return true
    }

    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
        view.onRequestCursorUpdates(cursorUpdateMode)
        return true
    }

    /** The composing text, or null when there is none. */
    private fun composingRange(e: Editable): IntRange? {
        val start = getComposingSpanStart(e)
        val end = getComposingSpanEnd(e)
        return if (start >= 0 && end > start) start until end else null
    }

    private fun updatePreedit() {
        val e = editable ?: return
        val range = composingRange(e)
        if (range == null) {
            // Some IMEs leave text without a composing span: treat it as committed.
            if (e.isNotEmpty()) flush() else view.setPreedit("", 0)
            return
        }
        val caret = (Selection.getSelectionEnd(e) - range.first).coerceIn(0, range.count())
        view.setPreedit(e.substring(range), caret)
    }

    /** Sends the text that is no longer composing, and clears the editable. */
    private fun flush() {
        val e = editable ?: return
        val start = composingRange(e)?.first
        if (start != null) {
            // Still composing: send only the text before the composing part.
            if (start > 0) {
                view.sendText(e.subSequence(0, start).toString())
                e.delete(0, start)
            }
            updatePreedit()
            return
        }
        if (e.isNotEmpty()) view.sendText(e.toString())
        e.clear()
        view.setPreedit("", 0)
        view.resetImeSelection()
    }
}
