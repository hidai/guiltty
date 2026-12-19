//! Copies the visible screen into a flat `i32` buffer for the UI.
//!
//! Layout (must match `Snapshot.kt`):
//! - header: `HEADER_LEN` ints, see the `H_*` indexes
//! - then `CELL_LEN` ints per cell, row by row: codepoint, fg ARGB, bg ARGB, flags

use alacritty_terminal::event::EventListener;
use alacritty_terminal::grid::Dimensions;
use alacritty_terminal::index::Point;
use alacritty_terminal::term::cell::Flags;
use alacritty_terminal::term::{Term, TermMode, point_to_viewport};
use alacritty_terminal::vte::ansi::CursorShape;

use crate::palette;

pub const HEADER_LEN: usize = 7;
pub const CELL_LEN: usize = 4;

pub const H_COLS: usize = 0;
pub const H_ROWS: usize = 1;
pub const H_CURSOR_COL: usize = 2;
/// -1 when the cursor is not on screen (scrolled back) or hidden.
pub const H_CURSOR_ROW: usize = 3;
pub const H_CURSOR_SHAPE: usize = 4;
pub const H_MODES: usize = 5;
pub const H_DEFAULT_BG: usize = 6;

/// Offsets of the fields in a cell. The codepoint is at offset 0.
pub const C_FG: usize = 1;
pub const C_BG: usize = 2;
pub const C_FLAGS: usize = 3;

pub const CURSOR_HIDDEN: i32 = 0;
pub const CURSOR_BLOCK: i32 = 1;
pub const CURSOR_UNDERLINE: i32 = 2;
pub const CURSOR_BEAM: i32 = 3;

pub const MODE_APP_CURSOR: i32 = 1;
pub const MODE_BRACKETED_PASTE: i32 = 1 << 1;
pub const MODE_MOUSE: i32 = 1 << 2;
pub const MODE_SGR_MOUSE: i32 = 1 << 3;
pub const MODE_ALT_SCREEN: i32 = 1 << 4;
/// Report mouse motion while a button is down (mode 1002).
pub const MODE_MOUSE_DRAG: i32 = 1 << 7;
/// Report all mouse motion (mode 1003).
pub const MODE_MOUSE_MOTION: i32 = 1 << 8;

pub const CELL_BOLD: i32 = 1;
pub const CELL_ITALIC: i32 = 1 << 1;
pub const CELL_UNDERLINE: i32 = 1 << 2;
pub const CELL_STRIKE: i32 = 1 << 3;
/// First half of a double-width character.
pub const CELL_WIDE: i32 = 1 << 4;
/// Second half of a double-width character, or padding before a wrapped one.
pub const CELL_SPACER: i32 = 1 << 5;

pub fn required_len<T>(term: &Term<T>) -> usize {
    HEADER_LEN + term.columns() * term.screen_lines() * CELL_LEN
}

/// Fills `out`. The caller must make sure `out.len() >= required_len(term)`.
pub fn fill<T: EventListener>(term: &Term<T>, out: &mut [i32]) {
    let rows = term.screen_lines();
    let content = term.renderable_content();
    let colors = content.colors;
    let cursor = content.cursor;
    let cursor_shape = match cursor.shape {
        CursorShape::Block | CursorShape::HollowBlock => CURSOR_BLOCK,
        CursorShape::Underline => CURSOR_UNDERLINE,
        CursorShape::Beam => CURSOR_BEAM,
        CursorShape::Hidden => CURSOR_HIDDEN,
    };
    let cursor_row = match point_to_viewport(content.display_offset, cursor.point) {
        Some(p) if cursor_shape != CURSOR_HIDDEN && p.line < rows => p.line as i32,
        _ => -1,
    };

    out[H_COLS] = term.columns() as i32;
    out[H_ROWS] = rows as i32;
    out[H_CURSOR_COL] = cursor.point.column.0 as i32;
    out[H_CURSOR_ROW] = cursor_row;
    out[H_CURSOR_SHAPE] = cursor_shape;
    out[H_MODES] = modes(content.mode);
    out[H_DEFAULT_BG] = palette::argb(palette::default_bg(colors));

    let mut i = HEADER_LEN;
    for indexed in content.display_iter {
        let cell = indexed.cell;
        let f = cell.flags;
        let fg = if f.contains(Flags::BOLD) { palette::bold(cell.fg) } else { cell.fg };
        let mut fg = palette::resolve(colors, fg);
        let mut bg = palette::resolve(colors, cell.bg);
        if f.contains(Flags::DIM) {
            fg = palette::dim(fg);
        }
        if f.contains(Flags::INVERSE) {
            std::mem::swap(&mut fg, &mut bg);
        }
        if f.contains(Flags::HIDDEN) {
            fg = bg;
        }
        let mut flags = 0;
        // Both halves of a wide character are selected if either half is.
        // `contains_cell` checks the first half; the second half is checked here.
        let point = indexed.point;
        let selected = content.selection.is_some_and(|r| {
            r.contains_cell(&indexed, point, CursorShape::Hidden)
                || (f.contains(Flags::WIDE_CHAR_SPACER)
                    && point.column.0 > 0
                    && r.contains(Point::new(point.line, point.column - 1)))
        });
        if selected {
            std::mem::swap(&mut fg, &mut bg);
        }
        if f.contains(Flags::BOLD) {
            flags |= CELL_BOLD;
        }
        if f.contains(Flags::ITALIC) {
            flags |= CELL_ITALIC;
        }
        if f.intersects(Flags::ALL_UNDERLINES) {
            flags |= CELL_UNDERLINE;
        }
        if f.contains(Flags::STRIKEOUT) {
            flags |= CELL_STRIKE;
        }
        if f.contains(Flags::WIDE_CHAR) {
            flags |= CELL_WIDE;
        }
        if f.intersects(Flags::WIDE_CHAR_SPACER | Flags::LEADING_WIDE_CHAR_SPACER) {
            flags |= CELL_SPACER;
        }
        // TODO: zero-width (combining) characters are dropped for now.
        out[i] = cell.c as i32;
        out[i + C_FG] = palette::argb(fg);
        out[i + C_BG] = palette::argb(bg);
        out[i + C_FLAGS] = flags;
        i += CELL_LEN;
    }
}

fn modes(mode: TermMode) -> i32 {
    let mut m = 0;
    if mode.contains(TermMode::APP_CURSOR) {
        m |= MODE_APP_CURSOR;
    }
    if mode.contains(TermMode::BRACKETED_PASTE) {
        m |= MODE_BRACKETED_PASTE;
    }
    if mode.intersects(TermMode::MOUSE_MODE) {
        m |= MODE_MOUSE;
    }
    if mode.contains(TermMode::SGR_MOUSE) {
        m |= MODE_SGR_MOUSE;
    }
    if mode.contains(TermMode::ALT_SCREEN) {
        m |= MODE_ALT_SCREEN;
    }
    if mode.contains(TermMode::MOUSE_DRAG) {
        m |= MODE_MOUSE_DRAG;
    }
    if mode.contains(TermMode::MOUSE_MOTION) {
        m |= MODE_MOUSE_MOTION;
    }
    m
}

#[cfg(test)]
mod tests {
    use super::*;
    use alacritty_terminal::event::VoidListener;
    use alacritty_terminal::index::{Column, Line};
    use alacritty_terminal::term::Config;
    use alacritty_terminal::term::test::TermSize;
    use alacritty_terminal::vte::ansi::Processor;

    fn term_with(input: &str, cols: usize) -> Term<VoidListener> {
        let mut term = Term::new(Config::default(), &TermSize::new(cols, 3), VoidListener);
        Processor::<alacritty_terminal::vte::ansi::StdSyncHandler>::new()
            .advance(&mut term, input.as_bytes());
        term
    }

    fn snapshot_term(term: &Term<VoidListener>) -> Vec<i32> {
        let mut out = vec![0; required_len(term)];
        fill(term, &mut out);
        out
    }

    fn snapshot_of(input: &str) -> Vec<i32> {
        snapshot_term(&term_with(input, 10))
    }

    fn cell(out: &[i32], col: usize, row: usize) -> &[i32] {
        let i = HEADER_LEN + (row * out[H_COLS] as usize + col) * CELL_LEN;
        &out[i..i + CELL_LEN]
    }

    /// A selected cell with default colors has a background other than the default one.
    fn selected(out: &[i32], col: usize, row: usize) -> bool {
        cell(out, col, row)[C_BG] != out[H_DEFAULT_BG]
    }

    #[test]
    fn wide_chars_and_colors() {
        let out = snapshot_of("\u{3042}\x1b[31mA\x1b[0m");
        assert_eq!(out[H_COLS], 10);
        assert_eq!(out[H_ROWS], 3);
        assert_eq!(out[H_CURSOR_COL], 3);
        assert_eq!(out[H_CURSOR_ROW], 0);

        let a = cell(&out, 0, 0);
        assert_eq!(a[0], 0x3042);
        assert_ne!(a[C_FLAGS] & CELL_WIDE, 0);
        assert_ne!(cell(&out, 1, 0)[C_FLAGS] & CELL_SPACER, 0);

        let red = cell(&out, 2, 0);
        assert_eq!(red[0], 'A' as i32);
        assert_eq!(red[C_FG], palette::argb(0xCC0000));
    }

    #[test]
    fn bold_uses_bright_colors() {
        let out = snapshot_of("\x1b[1;31mA\x1b[38;5;2mB\x1b[38;5;100mC");
        assert_eq!(cell(&out, 0, 0)[C_FG], palette::argb(0xEF2929));
        assert_eq!(cell(&out, 1, 0)[C_FG], palette::argb(0x8AE234));
        assert_eq!(cell(&out, 2, 0)[C_FG], palette::argb(0x878700));
    }

    #[test]
    fn modes_are_reported() {
        let out = snapshot_of("\x1b[?1h\x1b[?2004h\x1b[?1049h\x1b[?25l");
        let m = out[H_MODES];
        assert_ne!(m & MODE_APP_CURSOR, 0);
        assert_ne!(m & MODE_BRACKETED_PASTE, 0);
        assert_ne!(m & MODE_ALT_SCREEN, 0);
        assert_eq!(out[H_CURSOR_ROW], -1);
    }

    #[test]
    fn word_selection_with_wide_chars() {
        use alacritty_terminal::index::Side;
        use alacritty_terminal::selection::{Selection, SelectionType};

        // "ab " then three wide chars (6 cells) then " cd".
        let mut term = term_with("ab \u{65e5}\u{672c}\u{8a9e} cd", 20);
        let point = Point::new(Line(0), Column(5));
        term.selection = Some(Selection::new(SelectionType::Semantic, point, Side::Left));
        assert_eq!(term.selection_to_string().as_deref(), Some("\u{65e5}\u{672c}\u{8a9e}"));

        let out = snapshot_term(&term);
        assert!(!selected(&out, 1, 0));
        assert!(selected(&out, 3, 0));
        assert!(selected(&out, 8, 0));
        assert!(!selected(&out, 10, 0));
    }

    #[test]
    fn half_selected_wide_char_is_fully_selected() {
        use alacritty_terminal::index::Side;
        use alacritty_terminal::selection::{Selection, SelectionType};

        let mut term = term_with("\u{65e5}\u{672c}", 10);
        let mut sel = Selection::new(SelectionType::Simple, Point::new(Line(0), Column(0)), Side::Left);
        // End on the first half of the second wide character.
        sel.update(Point::new(Line(0), Column(2)), Side::Right);
        term.selection = Some(sel);

        let out = snapshot_term(&term);
        for col in 0..4 {
            assert!(selected(&out, col, 0), "col {col}");
        }
    }
}
