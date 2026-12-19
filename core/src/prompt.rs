//! Reads a line typed in the terminal before the remote shell starts, like the OpenSSH
//! client does for the host key question and the password.

use std::sync::Arc;

use tokio::sync::{Mutex, mpsc};
use unicode_width::UnicodeWidthChar;

use crate::session::{Command, Shared};

#[derive(Clone)]
pub struct Prompter {
    shared: Arc<Shared>,
    rx: Arc<Mutex<mpsc::UnboundedReceiver<Command>>>,
}

impl Prompter {
    pub fn new(shared: Arc<Shared>, rx: Arc<Mutex<mpsc::UnboundedReceiver<Command>>>) -> Self {
        Self { shared, rx }
    }

    pub fn print(&self, text: &str) {
        self.shared.feed(text.as_bytes());
    }

    /// Shows `prompt` and returns the line the user types, without the line end.
    /// Returns `None` if the user pressed Ctrl-C or the session was closed.
    /// With `echo == false` the typed text is not shown (passwords).
    pub async fn read_line(&self, prompt: &str, echo: bool) -> Option<String> {
        self.print(prompt);
        let mut rx = self.rx.lock().await;
        let mut line = String::new();
        loop {
            let bytes = match rx.recv().await {
                Some(Command::Write(bytes)) => bytes,
                // The size is kept in `Shared`; the SSH task reads it when it opens the PTY.
                Some(Command::Resize(_)) => continue,
                Some(Command::Close) | None => return None,
            };
            // Escape sequences (arrows, function keys) have no meaning here.
            if bytes.first() == Some(&0x1b) {
                continue;
            }
            // The app sends whole characters in each write.
            for c in String::from_utf8_lossy(&bytes).chars() {
                match c {
                    '\r' | '\n' => {
                        self.print("\r\n");
                        return Some(line);
                    }
                    '\x03' => {
                        self.print("^C\r\n");
                        return None;
                    }
                    '\x7f' | '\x08' => {
                        if let Some(c) = line.pop() {
                            self.erase(c, echo);
                        }
                    }
                    // Ctrl-U: clear the line.
                    '\x15' => {
                        while let Some(c) = line.pop() {
                            self.erase(c, echo);
                        }
                    }
                    c if c.is_control() => {}
                    c => {
                        if echo {
                            self.print(c.encode_utf8(&mut [0; 4]));
                        }
                        line.push(c);
                    }
                }
            }
        }
    }

    fn erase(&self, c: char, echo: bool) {
        if echo {
            let w = c.width().unwrap_or(1).max(1);
            self.print(&"\x08 \x08".repeat(w));
        }
    }
}
