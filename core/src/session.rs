//! One terminal session: terminal state plus the SSH connection that feeds it.

use std::path::PathBuf;
use std::sync::{Arc, Condvar, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

use alacritty_terminal::event::{Event, EventListener};
use alacritty_terminal::grid::{Dimensions, Scroll};
use alacritty_terminal::index::{Column, Point, Side};
use alacritty_terminal::selection::{Selection, SelectionType};
use alacritty_terminal::term::{Config, Term, viewport_to_point};
use alacritty_terminal::vte::ansi::Processor;
use tokio::sync::mpsc;
use zeroize::Zeroizing;

use crate::link;
use crate::snapshot;
use crate::ssh;

pub const EVENT_DIRTY: i32 = 1;
pub const EVENT_TITLE: i32 = 1 << 1;
pub const EVENT_CLOSED: i32 = 1 << 2;
/// The remote side set the clipboard (OSC 52). Read it with `take_clipboard`.
pub const EVENT_CLIPBOARD: i32 = 1 << 3;
/// Login worked. Read the method with `auth_method`.
pub const EVENT_AUTH: i32 = 1 << 4;

/// How the login worked. Values are shared with Kotlin (`Native.AUTH_*`).
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum AuthMethod {
    None = 1,
    Key = 2,
    Password = 3,
    KeyboardInteractive = 4,
}

pub struct ConnectParams {
    pub host: String,
    pub port: u16,
    pub user: String,
    /// OpenSSH format. Created when the first host key is accepted.
    pub known_hosts: PathBuf,
    /// OpenSSH private key without a passphrase, tried before passwords.
    pub private_key: Option<Zeroizing<String>>,
    /// Run this instead of the login shell, like OpenSSH `RemoteCommand`.
    pub command: Option<String>,
}

/// Terminal size in cells, plus the cell size in pixels.
#[derive(Clone, Copy, Debug)]
pub struct WindowSize {
    pub cols: u16,
    pub rows: u16,
    pub cell_w: u16,
    pub cell_h: u16,
}

impl WindowSize {
    /// alacritty_terminal needs at least 2 columns: a wide character takes 2 cells.
    pub fn new(cols: u16, rows: u16, cell_w: u16, cell_h: u16) -> Self {
        Self { cols: cols.max(2), rows: rows.max(1), cell_w, cell_h }
    }

    pub fn pixel_w(&self) -> u32 {
        self.cols as u32 * self.cell_w as u32
    }

    pub fn pixel_h(&self) -> u32 {
        self.rows as u32 * self.cell_h as u32
    }
}

impl Dimensions for WindowSize {
    fn total_lines(&self) -> usize {
        self.screen_lines()
    }

    fn screen_lines(&self) -> usize {
        self.rows as usize
    }

    fn columns(&self) -> usize {
        self.cols as usize
    }
}

#[derive(Debug)]
pub enum Command {
    Write(Vec<u8>),
    Resize(WindowSize),
    Close,
}

#[derive(Default)]
struct Pending {
    events: i32,
    title: String,
    clipboard: Option<String>,
    auth_method: Option<AuthMethod>,
}

/// State shared between the UI thread (through JNI) and the SSH task.
pub struct Shared {
    term: Mutex<TermState>,
    size: Mutex<WindowSize>,
    pending: Mutex<Pending>,
    wake: Condvar,
}

struct TermState {
    term: Term<Listener>,
    parser: Processor,
}

/// Receives events from the terminal parser.
#[derive(Clone)]
struct Listener {
    shared: std::sync::Weak<Shared>,
    tx: mpsc::UnboundedSender<Command>,
}

impl EventListener for Listener {
    fn send_event(&self, event: Event) {
        match event {
            // Replies to queries such as DA or DSR.
            Event::PtyWrite(s) => {
                let _ = self.tx.send(Command::Write(s.into_bytes()));
            }
            Event::Title(t) => self.post(EVENT_TITLE, |p| p.title = t),
            Event::ResetTitle => self.post(EVENT_TITLE, |p| p.title.clear()),
            // OSC 52 copy, for example from tmux. Reading the clipboard is not allowed
            // (Config::osc52 default), so a remote program cannot see what the user copied.
            Event::ClipboardStore(_, text) => self.post(EVENT_CLIPBOARD, |p| p.clipboard = Some(text)),
            // TODO(M2): bell, color queries.
            _ => {}
        }
    }
}

impl Listener {
    fn post(&self, events: i32, f: impl FnOnce(&mut Pending)) {
        if let Some(shared) = self.shared.upgrade() {
            shared.post(events, f);
        }
    }
}

pub struct Session {
    shared: Arc<Shared>,
    tx: mpsc::UnboundedSender<Command>,
}

impl Session {
    pub fn start(
        runtime: &tokio::runtime::Runtime,
        params: ConnectParams,
        cols: u16,
        rows: u16,
    ) -> Session {
        let (tx, rx) = mpsc::unbounded_channel();
        let shared = Arc::new_cyclic(|weak| {
            let listener = Listener { shared: weak.clone(), tx: tx.clone() };
            let size = WindowSize::new(cols, rows, 0, 0);
            Shared {
                term: Mutex::new(TermState {
                    term: Term::new(Config::default(), &size, listener),
                    parser: Processor::new(),
                }),
                size: Mutex::new(size),
                pending: Mutex::new(Pending::default()),
                wake: Condvar::new(),
            }
        });
        let task = runtime.spawn(ssh::run(params, shared.clone(), rx));
        // If the SSH task panics, close this session instead of leaving it hanging.
        let watched = shared.clone();
        runtime.spawn(async move {
            if let Err(e) = task.await
                && e.is_panic()
            {
                watched.close_with("Internal error. The connection was closed.");
            }
        });
        Session { shared, tx }
    }

    /// Sends user input to the remote side.
    pub fn write(&self, data: Vec<u8>) {
        lock(&self.shared.term).term.scroll_display(Scroll::Bottom);
        let _ = self.tx.send(Command::Write(data));
    }

    pub fn resize(&self, cols: u16, rows: u16, cell_w: u16, cell_h: u16) {
        let size = WindowSize::new(cols, rows, cell_w, cell_h);
        lock(&self.shared.term).term.resize(size);
        *lock(&self.shared.size) = size;
        let _ = self.tx.send(Command::Resize(size));
        self.shared.notify(EVENT_DIRTY);
    }

    pub fn scroll(&self, delta: i32) {
        lock(&self.shared.term).term.scroll_display(Scroll::Delta(delta));
        self.shared.notify(EVENT_DIRTY);
    }

    /// Starts a selection at a cell of the visible screen.
    /// `right` is true when the pointer is on the right half of the cell.
    pub fn select_start(&self, col: usize, row: usize, right: bool, ty: SelectionType) {
        let mut state = lock(&self.shared.term);
        let term = &mut state.term;
        let point = viewport_point(term, col, row);
        term.selection = Some(Selection::new(ty, point, side(right)));
        drop(state);
        self.shared.notify(EVENT_DIRTY);
    }

    pub fn select_update(&self, col: usize, row: usize, right: bool) {
        let mut state = lock(&self.shared.term);
        let term = &mut state.term;
        let point = viewport_point(term, col, row);
        if let Some(sel) = term.selection.as_mut() {
            sel.update(point, side(right));
        }
        drop(state);
        self.shared.notify(EVENT_DIRTY);
    }

    pub fn select_clear(&self) {
        let mut state = lock(&self.shared.term);
        if state.term.selection.take().is_some() {
            drop(state);
            self.shared.notify(EVENT_DIRTY);
        }
    }

    /// The selected text, or an empty string.
    pub fn selection_text(&self) -> String {
        let state = lock(&self.shared.term);
        state.term.selection_to_string().unwrap_or_default()
    }

    /// The link at a cell of the visible screen. Its cells are given in rows of the
    /// visible screen too, so they can be above or below it.
    pub fn link_at(&self, col: usize, row: usize) -> Option<ViewLink> {
        let state = lock(&self.shared.term);
        let term = &state.term;
        let link = link::link_at(term, viewport_point(term, col, row))?;
        let offset = term.grid().display_offset() as i32;
        let cell = |p: Point| (p.column.0 as i32, p.line.0 + offset);
        Some(ViewLink { uri: link.uri, start: cell(link.start), end: cell(link.end), explicit: link.explicit })
    }

    /// Replaces the contents of `out` with a snapshot of the screen.
    pub fn snapshot(&self, out: &mut Vec<i32>) {
        let state = lock(&self.shared.term);
        out.resize(snapshot::required_len(&state.term), 0);
        snapshot::fill(&state.term, out);
    }

    /// Blocks until something happens or the timeout ends.
    /// Returns and clears the pending `EVENT_*` bits.
    pub fn wait_events(&self, timeout: Duration) -> i32 {
        let p = lock(&self.shared.pending);
        let (mut p, _) = self
            .shared
            .wake
            .wait_timeout_while(p, timeout, |p| p.events == 0)
            .unwrap_or_else(PoisonError::into_inner);
        std::mem::take(&mut p.events)
    }

    /// Text from the last OSC 52 copy, or an empty string.
    pub fn take_clipboard(&self) -> String {
        lock(&self.shared.pending).clipboard.take().unwrap_or_default()
    }

    /// The login method, once login worked.
    pub fn auth_method(&self) -> Option<AuthMethod> {
        lock(&self.shared.pending).auth_method
    }

    pub fn title(&self) -> String {
        lock(&self.shared.pending).title.clone()
    }

    pub fn close(&self) {
        let _ = self.tx.send(Command::Close);
    }
}

/// A link, with its first and last cells as (column, row) of the visible screen.
pub struct ViewLink {
    pub uri: String,
    pub start: (i32, i32),
    pub end: (i32, i32),
    pub explicit: bool,
}

/// Converts a cell of the visible screen to a grid point, so the selection stays on
/// the same text when the view scrolls.
fn viewport_point<T>(term: &Term<T>, col: usize, row: usize) -> Point {
    let col = col.min(term.columns() - 1);
    let row = row.min(term.screen_lines() - 1);
    viewport_to_point(term.grid().display_offset(), Point::new(row, Column(col)))
}

/// Locks `m`. A panic while it was held does not make it unusable: the session goes on.
fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

fn side(right: bool) -> Side {
    if right { Side::Right } else { Side::Left }
}

impl Shared {
    pub fn set_auth_method(&self, method: AuthMethod) {
        self.post(EVENT_AUTH, |p| p.auth_method = Some(method));
    }

    /// Changes the pending state with `f`, then wakes `wait_events` with `events`.
    fn post(&self, events: i32, f: impl FnOnce(&mut Pending)) {
        let mut p = lock(&self.pending);
        f(&mut p);
        // If bits were already set, `wait_events` has been woken already.
        let was_empty = p.events == 0;
        p.events |= events;
        if was_empty {
            self.wake.notify_all();
        }
    }

    /// Shows why the session ended and how to go on, then reports `EVENT_CLOSED`.
    pub fn close_with(&self, reason: &str) {
        self.feed(format!("\r\n[{reason} Enter: reconnect \u{b7} Ctrl+Shift+W: close tab]\r\n").as_bytes());
        self.notify(EVENT_CLOSED);
    }

    pub fn size(&self) -> WindowSize {
        *lock(&self.size)
    }

    /// Feeds bytes from the remote side (or our own status messages) into the terminal.
    pub fn feed(&self, bytes: &[u8]) {
        let mut state = lock(&self.term);
        let TermState { term, parser } = &mut *state;
        parser.advance(term, bytes);
        drop(state);
        self.notify(EVENT_DIRTY);
    }

    pub fn notify(&self, events: i32) {
        self.post(events, |_| {});
    }
}
