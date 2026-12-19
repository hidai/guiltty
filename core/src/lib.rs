//! Native core of the terminal app: VT engine (alacritty_terminal) and SSH (russh).
//! The Android UI talks to it through the functions in `jni_api`.

mod crash;
mod jni_api;
mod link;
pub mod keys;
mod palette;
mod prompt;
pub mod session;
pub mod snapshot;
mod ssh;
