//! Feeds odd input and sizes to the terminal engine; it must not panic.

use alacritty_terminal::event::VoidListener;
use alacritty_terminal::index::{Column, Line, Point, Side};
use alacritty_terminal::selection::{Selection, SelectionType};
use alacritty_terminal::term::{Config, Term};
use alacritty_terminal::vte::ansi::{Processor, StdSyncHandler};
use guilttycore::session::WindowSize;
use guilttycore::snapshot;

fn feed(term: &mut Term<VoidListener>, bytes: &[u8]) {
    Processor::<StdSyncHandler>::new().advance(term, bytes);
}

fn size(cols: u16, rows: u16) -> WindowSize {
    WindowSize::new(cols, rows, 0, 0)
}

fn snap(term: &Term<VoidListener>) {
    let mut out = vec![0; snapshot::required_len(term)];
    snapshot::fill(term, &mut out);
}

#[test]
fn tiny_terminal_with_wide_chars() {
    // The session never gives the engine fewer than 2 columns: with 1 column,
    // alacritty_terminal panics on a wide character.
    for (cols, rows) in [(0, 0), (1, 1), (2, 1), (1, 3), (3, 1)] {
        let mut term = Term::new(Config::default(), &size(cols, rows), VoidListener);
        feed(&mut term, "Connecting...\r\n\u{65e5}\u{672c}\u{8a9e}abc\x1b[31m\u{1F600}\r\n".as_bytes());
        snap(&term);
        term.selection = Some(Selection::new(SelectionType::Semantic, Point::new(Line(0), Column(0)), Side::Left));
        snap(&term);
        let _ = term.selection_to_string();
        term.resize(size(80, 24));
        feed(&mut term, "\u{65e5}\u{672c}".as_bytes());
        snap(&term);
        term.resize(size(1, 1));
        snap(&term);
    }
}

#[test]
fn random_bytes_and_resizes() {
    // Simple deterministic pseudo random bytes.
    let mut x: u32 = 12345;
    let mut next = || {
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        x
    };
    let mut term = Term::new(Config::default(), &size(80, 24), VoidListener);
    for round in 0..2000 {
        let len = (next() % 64) as usize;
        let bytes: Vec<u8> = (0..len).map(|_| (next() & 0xff) as u8).collect();
        feed(&mut term, &bytes);
        if round % 50 == 0 {
            term.resize(size((next() % 120) as u16, (next() % 50) as u16));
        }
        if round % 7 == 0 {
            let p = Point::new(Line((next() % 24) as i32 - 5), Column((next() % 80) as usize));
            let mut sel = Selection::new(SelectionType::Simple, p, Side::Left);
            sel.update(Point::new(Line(0), Column(0)), Side::Right);
            term.selection = Some(sel);
            let _ = term.selection_to_string();
        }
        snap(&term);
    }
}
