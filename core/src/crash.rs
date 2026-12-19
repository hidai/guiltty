//! Writes panic reports to a file, so the app can show them at the next start.
//! Devices without developer options give no other way to see them.

use std::io::Write;
use std::path::PathBuf;
use std::sync::OnceLock;

static CRASH_LOG: OnceLock<PathBuf> = OnceLock::new();

pub fn init(path: PathBuf) {
    if CRASH_LOG.set(path).is_err() {
        return;
    }
    let path = CRASH_LOG.get().unwrap();
    let default_hook = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let report = format!(
            "Rust panic: {info}\nthread: {}\n{}\n",
            std::thread::current().name().unwrap_or("?"),
            std::backtrace::Backtrace::force_capture()
        );
        log::error!("{report}");
        if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(path) {
            let _ = f.write_all(report.as_bytes());
        }
        default_hook(info);
    }));
}
