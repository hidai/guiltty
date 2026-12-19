package io.github.hidai.guiltty

/** Layout of the snapshot buffer. Must match core/src/snapshot.rs. */
object Snapshot {
    const val HEADER_LEN = 7
    const val CELL_LEN = 4

    const val H_COLS = 0
    const val H_ROWS = 1
    const val H_CURSOR_COL = 2
    const val H_CURSOR_ROW = 3
    const val H_CURSOR_SHAPE = 4
    const val H_MODES = 5
    const val H_DEFAULT_BG = 6

    /** Offsets of the fields in a cell. The codepoint is at offset 0. */
    const val C_FG = 1
    const val C_BG = 2
    const val C_FLAGS = 3

    const val CURSOR_BLOCK = 1
    const val CURSOR_UNDERLINE = 2
    const val CURSOR_BEAM = 3

    const val MODE_APP_CURSOR = 1
    const val MODE_BRACKETED_PASTE = 1 shl 1
    const val MODE_MOUSE = 1 shl 2
    const val MODE_SGR_MOUSE = 1 shl 3
    const val MODE_ALT_SCREEN = 1 shl 4
    const val MODE_MOUSE_DRAG = 1 shl 7
    const val MODE_MOUSE_MOTION = 1 shl 8

    const val CELL_BOLD = 1
    const val CELL_ITALIC = 1 shl 1
    const val CELL_UNDERLINE = 1 shl 2
    const val CELL_STRIKE = 1 shl 3
    const val CELL_WIDE = 1 shl 4
    const val CELL_SPACER = 1 shl 5
}
