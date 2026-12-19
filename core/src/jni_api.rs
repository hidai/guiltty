//! JNI entry points, bound to `io.github.hidai.guiltty.Native` (see `Native.kt`).
//!
//! A session handle is a pointer to a boxed `Session`, passed to Kotlin as a `long`.
//! Kotlin must call `destroy` exactly once and must not use the handle after that.

use std::cell::RefCell;
use std::sync::OnceLock;
use std::time::Duration;

use alacritty_terminal::selection::SelectionType;
use anyhow::Context;
use jni::{Env, EnvUnowned};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JByteArray, JIntArray, JObject, JString};
use jni::sys::{jboolean, jint, jlong};
use tokio::runtime::Runtime;

use crate::keys;
use crate::session::{ConnectParams, Session};
use zeroize::Zeroizing;

fn runtime() -> &'static Runtime {
    static RT: OnceLock<Runtime> = OnceLock::new();
    RT.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("guilttycore")
            .enable_all()
            .build()
            .expect("failed to start tokio runtime")
    })
}

/// Runs `f` so that an error or a panic becomes a Java exception instead of ending the process.
fn guard<'c, T: Default>(env: &mut EnvUnowned<'c>, f: impl FnOnce(&mut Env<'c>) -> anyhow::Result<T>) -> T {
    env.with_env(|env| {
        f(env).map_err(|e| match e.downcast::<jni::errors::Error>() {
            Ok(e) => e,
            Err(e) => jni::errors::Error::ParseFailed(format!("{e:#}")),
        })
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// # Safety
/// `h` must be a live handle returned by `connect`.
unsafe fn session<'a>(h: jlong) -> &'a Session {
    unsafe { &*(h as *const Session) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_connect<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    host: JString<'c>,
    port: jint,
    user: JString<'c>,
    known_hosts: JString<'c>,
    private_key: JByteArray<'c>,
    command: JString<'c>,
    cols: jint,
    rows: jint,
) -> jlong {
    guard(&mut env, |env| {
        let params = ConnectParams {
            host: host.try_to_string(env)?,
            port: port as u16,
            user: user.try_to_string(env)?,
            known_hosts: known_hosts.try_to_string(env)?.into(),
            private_key: pem_from_java(env, &private_key)?,
            command: Some(command.try_to_string(env)?).filter(|c| !c.trim().is_empty()),
        };
        let s = Session::start(runtime(), params, cols as u16, rows as u16);
        Ok(Box::into_raw(Box::new(s)) as jlong)
    })
}

/// An empty or null array means "no key".
fn pem_from_java(env: &Env, array: &JByteArray) -> jni::errors::Result<Option<Zeroizing<String>>> {
    if array.is_null() {
        return Ok(None);
    }
    let bytes = Zeroizing::new(env.convert_byte_array(array)?);
    if bytes.is_empty() {
        return Ok(None);
    }
    Ok(std::str::from_utf8(&bytes).ok().map(|s| Zeroizing::new(s.to_owned())))
}

/// Returns a new Ed25519 private key in OpenSSH format.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_generateKey<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    comment: JString<'c>,
) -> JByteArray<'c> {
    guard(&mut env, |env| {
        let pem = keys::generate_ed25519(&comment.try_to_string(env)?)?;
        Ok(env.byte_array_from_slice(pem.as_bytes())?)
    })
}

/// Returns the `authorized_keys` line for a private key in OpenSSH format.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_publicKey<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    private_key: JByteArray<'c>,
) -> JString<'c> {
    guard(&mut env, |env| {
        let pem = pem_from_java(env, &private_key)?.context("no private key")?;
        Ok(JString::new(env, keys::public_key_line(&pem)?)?)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_write<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    data: JByteArray<'c>,
) {
    guard(&mut env, |env| {
        let bytes = env.convert_byte_array(&data)?;
        unsafe { session(h) }.write(bytes);
        Ok(())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_resize<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    cols: jint,
    rows: jint,
    cell_w: jint,
    cell_h: jint,
) {
    guard(&mut env, |_| {
        unsafe { session(h) }.resize(cols as u16, rows as u16, cell_w as u16, cell_h as u16);
        Ok(())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_scroll<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    delta: jint,
) {
    guard(&mut env, |_| {
        unsafe { session(h) }.scroll(delta);
        Ok(())
    })
}

/// `kind`: 0 simple, 1 word, 2 line, 3 block.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_selectStart<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    col: jint,
    row: jint,
    right: jboolean,
    kind: jint,
) {
    let kind = match kind {
        1 => SelectionType::Semantic,
        2 => SelectionType::Lines,
        3 => SelectionType::Block,
        _ => SelectionType::Simple,
    };
    guard(&mut env, |_| {
        unsafe { session(h) }.select_start(col.max(0) as usize, row.max(0) as usize, right, kind);
        Ok(())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_selectUpdate<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    col: jint,
    row: jint,
    right: jboolean,
) {
    guard(&mut env, |_| {
        unsafe { session(h) }.select_update(col.max(0) as usize, row.max(0) as usize, right);
        Ok(())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_selectClear<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
) {
    guard(&mut env, |_| {
        unsafe { session(h) }.select_clear();
        Ok(())
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_selectionText<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
) -> JString<'c> {
    guard(&mut env, |env| Ok(JString::new(env, unsafe { session(h) }.selection_text())?))
}

/// Returns the URI of the link at a cell, or an empty string. When there is one, `out`
/// gets its first and last cells and whether it is an OSC 8 hyperlink:
/// start col, start row, end col, end row, explicit (0 or 1).
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_linkAt<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    col: jint,
    row: jint,
    out: JIntArray<'c>,
) -> JString<'c> {
    guard(&mut env, |env| {
        let Some(link) = unsafe { session(h) }.link_at(col.max(0) as usize, row.max(0) as usize) else {
            return Ok(JString::new(env, "")?);
        };
        let range = [link.start.0, link.start.1, link.end.0, link.end.1, link.explicit as i32];
        out.set_region(env, 0, &range)?;
        Ok(JString::new(env, link.uri)?)
    })
}

/// Returns the length the snapshot needs. Copies it into `out` only if `out` is large enough,
/// so the caller can grow its array and call again.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_snapshot<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    out: JIntArray<'c>,
) -> jint {
    thread_local! {
        static BUF: RefCell<Vec<i32>> = const { RefCell::new(Vec::new()) };
    }
    guard(&mut env, |env| {
        BUF.with_borrow_mut(|buf| {
            unsafe { session(h) }.snapshot(buf);
            if out.len(env)? >= buf.len() {
                out.set_region(env, 0, buf)?;
            }
            Ok(buf.len() as jint)
        })
    })
}

/// Blocks up to `timeout_ms`. Returns `EVENT_*` bits from `session.rs`.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_waitEvents<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
    timeout_ms: jint,
) -> jint {
    guard(&mut env, |_| Ok(unsafe { session(h) }.wait_events(Duration::from_millis(timeout_ms.max(0) as u64))))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_title<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
) -> JString<'c> {
    guard(&mut env, |env| Ok(JString::new(env, unsafe { session(h) }.title())?))
}

/// For example "ED25519 SHA256:abc...", for a public key line.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_fingerprint<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    public_key: JString<'c>,
) -> JString<'c> {
    guard(&mut env, |env| {
        let fp = keys::fingerprint(&public_key.try_to_string(env)?)?;
        Ok(JString::new(env, fp)?)
    })
}

/// 0 before login, else an `AuthMethod` value.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_authMethod<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
) -> jint {
    guard(&mut env, |_| Ok(unsafe { session(h) }.auth_method().map_or(0, |m| m as jint)))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_takeClipboard<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
) -> JString<'c> {
    guard(&mut env, |env| Ok(JString::new(env, unsafe { session(h) }.take_clipboard())?))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_destroy<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    h: jlong,
) {
    guard(&mut env, |_| {
        unsafe { Box::from_raw(h as *mut Session) }.close();
        Ok(())
    })
}

/// Starts logging, sets where a panic report is written, and installs the panic hook.
/// Call once at start.
#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_hidai_guiltty_Native_init<'c>(
    mut env: EnvUnowned<'c>,
    _this: JObject<'c>,
    crash_log: JString<'c>,
) {
    #[cfg(target_os = "android")]
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("guilttycore"),
    );
    guard(&mut env, |env| {
        crate::crash::init(crash_log.try_to_string(env)?.into());
        Ok(())
    })
}
