//! Finds the link under a cell: an OSC 8 hyperlink, or an http(s) URL in the text.
//!
//! Only `http` and `https` links are returned. Other schemes (`intent:`, `file:`, ...)
//! could start any app on the device, and the remote side controls the text.

use alacritty_terminal::grid::Dimensions;
use alacritty_terminal::index::{Column, Line, Point};
use alacritty_terminal::term::Term;
use alacritty_terminal::term::cell::{Cell, Flags};

/// A wrapped line is not followed further than this many rows up or down.
const MAX_WRAPPED_ROWS: i32 = 100;

#[derive(Debug, PartialEq)]
pub struct Link {
    pub uri: String,
    /// First cell of the link.
    pub start: Point,
    /// Last cell of the link. For a wide character this is its second half.
    pub end: Point,
    /// True for an OSC 8 hyperlink, whose text can be different from `uri`.
    pub explicit: bool,
}

pub fn link_at<T>(term: &Term<T>, point: Point) -> Option<Link> {
    let cells = wrapped_line(term, point.line);
    let point = if term.grid()[point].flags.contains(Flags::WIDE_CHAR_SPACER) && point.column.0 > 0 {
        Point::new(point.line, point.column - 1)
    } else {
        point
    };
    let index = cells.iter().position(|c| c.point == point)?;
    hyperlink_at(&cells, index).or_else(|| url_at(&cells, index))
}

struct LineCell<'a> {
    point: Point,
    cell: &'a Cell,
}

impl LineCell<'_> {
    /// The last cell this character uses.
    fn end(&self) -> Point {
        if self.cell.flags.contains(Flags::WIDE_CHAR) {
            Point::new(self.point.line, self.point.column + 1)
        } else {
            self.point
        }
    }
}

/// The characters of the line at `line`, joined over soft wraps. Spacer cells of wide
/// characters are left out, so there is one entry per character.
fn wrapped_line<T>(term: &Term<T>, line: Line) -> Vec<LineCell<'_>> {
    let grid = term.grid();
    let wraps = |l: i32| grid[Line(l)][term.last_column()].flags.contains(Flags::WRAPLINE);
    let top = term.topmost_line().0.max(line.0 - MAX_WRAPPED_ROWS);
    let bottom = term.bottommost_line().0.min(line.0 + MAX_WRAPPED_ROWS);
    let mut first = line.0;
    while first > top && wraps(first - 1) {
        first -= 1;
    }
    let mut last = line.0;
    while last < bottom && wraps(last) {
        last += 1;
    }

    let mut cells = Vec::new();
    for l in first..=last {
        for col in 0..term.columns() {
            let point = Point::new(Line(l), Column(col));
            let cell = &grid[point];
            if !cell.flags.intersects(Flags::WIDE_CHAR_SPACER | Flags::LEADING_WIDE_CHAR_SPACER) {
                cells.push(LineCell { point, cell });
            }
        }
    }
    cells
}

/// The OSC 8 hyperlink at `index`, over all the cells next to it with the same link.
fn hyperlink_at(cells: &[LineCell], index: usize) -> Option<Link> {
    let link = cells[index].cell.hyperlink()?;
    if !is_web_uri(link.uri()) {
        return None;
    }
    let same = |c: &LineCell| c.cell.hyperlink().as_ref() == Some(&link);
    let start = cells[..index].iter().rposition(|c| !same(c)).map_or(0, |i| i + 1);
    let end = cells[index..].iter().position(|c| !same(c)).map_or(cells.len(), |i| index + i);
    Some(Link {
        uri: link.uri().to_owned(),
        start: cells[start].point,
        end: cells[end - 1].end(),
        explicit: true,
    })
}

fn url_at(cells: &[LineCell], index: usize) -> Option<Link> {
    let text: Vec<char> = cells.iter().map(|c| c.cell.c).collect();
    let range = find_urls(&text).into_iter().find(|r| r.contains(&index))?;
    Some(Link {
        uri: text[range.clone()].iter().collect(),
        start: cells[range.start].point,
        end: cells[range.end - 1].end(),
        explicit: false,
    })
}

fn is_web_uri(uri: &str) -> bool {
    let lower = uri.get(..8).unwrap_or(uri).to_ascii_lowercase();
    let prefix = if lower.starts_with("https://") {
        8
    } else if lower.starts_with("http://") {
        7
    } else {
        return false;
    };
    uri.len() > prefix
}

/// Ranges of `text` that are http(s) URLs.
fn find_urls(text: &[char]) -> Vec<std::ops::Range<usize>> {
    let mut found = Vec::new();
    let mut i = 0;
    while i < text.len() {
        let Some(prefix) = scheme_len(&text[i..]) else {
            i += 1;
            continue;
        };
        let mut end = i + prefix;
        while end < text.len() && is_url_char(text[end]) {
            end += 1;
        }
        end = trim_end(&text[i..end]) + i;
        if end > i + prefix {
            found.push(i..end);
            i = end;
        } else {
            i += prefix;
        }
    }
    found
}

/// The length of "http://" or "https://" when `text` starts with it, in any case.
fn scheme_len(text: &[char]) -> Option<usize> {
    ["https://", "http://"].into_iter().find_map(|s| {
        let n = s.chars().count();
        let head = text.get(..n)?;
        head.iter().zip(s.chars()).all(|(a, b)| a.eq_ignore_ascii_case(&b)).then_some(n)
    })
}

fn is_url_char(c: char) -> bool {
    !c.is_whitespace()
        && !c.is_control()
        // Box drawing: tmux pane borders.
        && !('\u{2500}'..='\u{257f}').contains(&c)
        && !matches!(
            c,
            '\0' | '<' | '>' | '"' | '`' | '{' | '|' | '}' | '\\' | '^'
                | '、' | '。' | '「' | '」' | '『' | '』' | '（' | '）' | '【' | '】'
        )
}

/// The length of `url` without punctuation at its end that is likely part of the sentence.
fn trim_end(url: &[char]) -> usize {
    let mut end = url.len();
    while end > 0 {
        let count = |c: char| url[..end].iter().filter(|&&x| x == c).count();
        let drop = match url[end - 1] {
            '.' | ',' | ':' | ';' | '!' | '?' | '\'' | '"' => true,
            ')' => count('(') < count(')'),
            ']' => count('[') < count(']'),
            _ => false,
        };
        if !drop {
            break;
        }
        end -= 1;
    }
    end
}

#[cfg(test)]
mod tests {
    use super::*;
    use alacritty_terminal::event::VoidListener;
    use alacritty_terminal::term::Config;
    use alacritty_terminal::term::test::TermSize;
    use alacritty_terminal::vte::ansi::{Processor, StdSyncHandler};

    fn term_with(input: &str, cols: usize) -> Term<VoidListener> {
        let mut term = Term::new(Config::default(), &TermSize::new(cols, 5), VoidListener);
        Processor::<StdSyncHandler>::new().advance(&mut term, input.as_bytes());
        term
    }

    fn at(term: &Term<VoidListener>, col: usize, line: i32) -> Option<Link> {
        link_at(term, Point::new(Line(line), Column(col)))
    }

    fn p(col: usize, line: i32) -> Point {
        Point::new(Line(line), Column(col))
    }

    fn urls(s: &str) -> Vec<String> {
        let text: Vec<char> = s.chars().collect();
        find_urls(&text).into_iter().map(|r| text[r].iter().collect()).collect()
    }

    #[test]
    fn plain_url() {
        let term = term_with("see https://a.example/x?q=1. ok", 40);
        assert_eq!(at(&term, 0, 0), None);
        let link = at(&term, 10, 0).unwrap();
        assert_eq!(link.uri, "https://a.example/x?q=1");
        assert_eq!((link.start, link.end), (p(4, 0), p(26, 0)));
        assert!(!link.explicit);
        assert_eq!(at(&term, 27, 0), None);
    }

    #[test]
    fn url_over_soft_wrap() {
        let term = term_with("x http://abc.example/long", 10);
        let link = at(&term, 1, 2).unwrap();
        assert_eq!(link.uri, "http://abc.example/long");
        assert_eq!((link.start, link.end), (p(2, 0), p(4, 2)));
    }

    #[test]
    fn hard_line_break_ends_url() {
        let term = term_with("http://a.example/\r\nmore", 40);
        assert_eq!(at(&term, 0, 0).unwrap().uri, "http://a.example/");
        assert_eq!(at(&term, 0, 1), None);
    }

    #[test]
    fn japanese_around_url() {
        // "見て " then the URL, then "。次".
        let term = term_with("\u{898b}\u{3066} https://ja.example/\u{7aef}\u{672b}\u{3002}\u{6b21}", 60);
        // The second half of a wide char in the URL.
        let link = at(&term, 25, 0).unwrap();
        assert_eq!(link.uri, "https://ja.example/\u{7aef}\u{672b}");
        assert_eq!((link.start, link.end), (p(5, 0), p(27, 0)));
    }

    #[test]
    fn hyperlink() {
        let term = term_with("a \x1b]8;;https://example.com/\x1b\\link\x1b]8;;\x1b\\ b", 20);
        assert_eq!(at(&term, 0, 0), None);
        let link = at(&term, 3, 0).unwrap();
        assert_eq!(link.uri, "https://example.com/");
        assert_eq!((link.start, link.end), (p(2, 0), p(5, 0)));
        assert!(link.explicit);
    }

    #[test]
    fn hyperlink_with_other_scheme_is_ignored() {
        let term = term_with("\x1b]8;;file:///etc/passwd\x1b\\passwd\x1b]8;;\x1b\\", 20);
        assert_eq!(at(&term, 1, 0), None);
    }

    #[test]
    fn trailing_punctuation_and_brackets() {
        assert_eq!(urls("(https://x.example/a_(b)) and"), ["https://x.example/a_(b)"]);
        assert_eq!(urls("\"http://x.example/\","), ["http://x.example/"]);
        assert_eq!(urls("[http://x.example/]"), ["http://x.example/"]);
        assert_eq!(urls("HTTPS://X.example"), ["HTTPS://X.example"]);
        assert_eq!(urls("https:// http://"), Vec::<String>::new());
    }

    #[test]
    fn stop_chars() {
        assert_eq!(urls("https://a.example/x\u{2502}vim"), ["https://a.example/x"]);
        assert_eq!(urls("\u{ff08}https://a.example/\u{ff09}"), ["https://a.example/"]);
        assert_eq!(urls("https://a.example/\u{3000}x"), ["https://a.example/"]);
        assert_eq!(urls("<http://a.example/>"), ["http://a.example/"]);
    }

    #[test]
    fn two_urls() {
        assert_eq!(urls("http://a.example http://b.example"), ["http://a.example", "http://b.example"]);
    }

    #[test]
    fn web_uri() {
        assert!(is_web_uri("https://x"));
        assert!(is_web_uri("HTTP://x"));
        assert!(!is_web_uri("https://"));
        assert!(!is_web_uri("intent://x"));
        assert!(!is_web_uri("mailto:a@example.com"));
    }
}
