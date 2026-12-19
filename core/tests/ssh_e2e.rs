//! End-to-end test of `Session` against a small in-process SSH server.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};

use russh::keys::decode_secret_key;
use russh::server::{self, Auth, Msg, Server as _};
use russh::{Channel, ChannelId, MethodKind, MethodSet, Pty};
use guilttycore::keys;
use guilttycore::session::{AuthMethod, ConnectParams, EVENT_CLIPBOARD, EVENT_CLOSED, Session};
use guilttycore::snapshot::{C_FLAGS, CELL_LEN, CELL_SPACER, H_COLS, H_ROWS, HEADER_LEN};

const PASSWORD: &str = "secret";

const OTP: &str = "123456";

enum AuthMode {
    Password,
    /// keyboard-interactive with one hidden prompt, like a one-time code.
    KeyboardInteractive,
}

#[derive(Clone)]
struct TestServer {
    /// The only public key accepted, as an `authorized_keys` line.
    authorized_key: Option<String>,
}

impl server::Server for TestServer {
    type Handler = Self;
    fn new_client(&mut self, _: Option<std::net::SocketAddr>) -> Self {
        self.clone()
    }
}

impl server::Handler for TestServer {
    type Error = russh::Error;

    async fn auth_publickey(&mut self, _user: &str, key: server::VerifiedPublicKey<'_>) -> Result<Auth, Self::Error> {
        let line = key.public_key.to_openssh().unwrap();
        let ok = self.authorized_key.as_deref().is_some_and(|k| k.starts_with(&line));
        Ok(if ok {
            Auth::Accept
        } else {
            Auth::Reject {
                proceed_with_methods: Some(MethodSet::from(&[MethodKind::PublicKey, MethodKind::Password][..])),
                partial_success: false,
            }
        })
    }

    async fn auth_password(&mut self, _user: &str, password: &str) -> Result<Auth, Self::Error> {
        Ok(if password == PASSWORD {
            Auth::Accept
        } else {
            // Like OpenSSH: password stays available for another try.
            Auth::Reject {
                proceed_with_methods: Some(MethodSet::from(&[MethodKind::Password][..])),
                partial_success: false,
            }
        })
    }

    async fn auth_keyboard_interactive<'a>(
        &'a mut self,
        _user: &str,
        _submethods: &str,
        response: Option<server::Response<'a>>,
    ) -> Result<Auth, Self::Error> {
        Ok(match response.and_then(|mut r| r.next()) {
            None => Auth::Partial {
                name: "".into(),
                instructions: "Use your token.".into(),
                prompts: vec![("Verification code: ".into(), false)].into(),
            },
            Some(answer) if &answer[..] == OTP.as_bytes() => Auth::Accept,
            Some(_) => Auth::reject(),
        })
    }

    async fn channel_open_session(
        &mut self,
        _channel: Channel<Msg>,
        reply: server::ChannelOpenHandle,
        _session: &mut server::Session,
    ) -> Result<(), Self::Error> {
        reply.accept().await;
        Ok(())
    }

    async fn pty_request(
        &mut self,
        channel: ChannelId,
        term: &str,
        cols: u32,
        rows: u32,
        _pw: u32,
        _ph: u32,
        _modes: &[(Pty, u32)],
        session: &mut server::Session,
    ) -> Result<(), Self::Error> {
        session.channel_success(channel)?;
        session.data(channel, format!("PTY {term} {cols}x{rows}\r\n").into_bytes())?;
        Ok(())
    }

    async fn shell_request(&mut self, channel: ChannelId, session: &mut server::Session) -> Result<(), Self::Error> {
        session.channel_success(channel)?;
        // Japanese text checks that wide characters reach the screen.
        session.data(channel, "READY \u{65e5}\u{672c}\r\n".as_bytes().to_vec())?;
        Ok(())
    }

    async fn exec_request(&mut self, channel: ChannelId, data: &[u8], session: &mut server::Session) -> Result<(), Self::Error> {
        session.channel_success(channel)?;
        session.data(channel, format!("EXEC {}\r\n", String::from_utf8_lossy(data)).into_bytes())?;
        Ok(())
    }

    async fn data(&mut self, channel: ChannelId, data: &[u8], session: &mut server::Session) -> Result<(), Self::Error> {
        if data == b"copy" {
            // OSC 52: put "hello" (base64) on the clipboard, like tmux does.
            session.data(channel, b"\x1b]52;c;aGVsbG8=\x07".to_vec())?;
            return Ok(());
        }
        if data == b"exit" {
            session.exit_status_request(channel, 7)?;
            session.eof(channel)?;
            session.close(channel)?;
            return Ok(());
        }
        let reply = format!("ECHO {}\r\n", String::from_utf8_lossy(data));
        session.data(channel, reply.into_bytes())?;
        Ok(())
    }

    async fn window_change_request(
        &mut self,
        channel: ChannelId,
        cols: u32,
        rows: u32,
        _pw: u32,
        _ph: u32,
        session: &mut server::Session,
    ) -> Result<(), Self::Error> {
        session.data(channel, format!("SIZE {cols}x{rows}\r\n").into_bytes())?;
        Ok(())
    }
}

/// Starts the server on its own thread and returns its port.
fn start_server(mode: AuthMode, authorized_key: Option<String>) -> u16 {
    let (tx, rx) = std::sync::mpsc::channel();
    std::thread::spawn(move || {
        let rt = tokio::runtime::Runtime::new().unwrap();
        rt.block_on(async move {
            let config = Arc::new(server::Config {
                keys: vec![decode_secret_key(&keys::generate_ed25519("test server").unwrap(), None).unwrap()],
                auth_rejection_time: Duration::from_millis(10),
                auth_rejection_time_initial: Some(Duration::ZERO),
                methods: MethodSet::from(match mode {
                    AuthMode::Password => &[MethodKind::PublicKey, MethodKind::Password][..],
                    AuthMode::KeyboardInteractive => &[MethodKind::KeyboardInteractive][..],
                }),
                ..Default::default()
            });
            let listener = tokio::net::TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
            tx.send(listener.local_addr().unwrap().port()).unwrap();
            let _ = TestServer { authorized_key }.run_on_socket(config, &listener).await;
        });
    });
    rx.recv().unwrap()
}

/// A fresh known_hosts path for one test.
fn known_hosts_path(name: &str) -> PathBuf {
    let dir = std::env::temp_dir().join(format!("guilttycore-test-{}-{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    std::fs::create_dir_all(&dir).unwrap();
    dir.join("known_hosts")
}

/// Password login without a key or a command.
fn params(port: u16, known_hosts: &Path) -> ConnectParams {
    ConnectParams {
        host: "127.0.0.1".into(),
        port,
        user: "tester".into(),
        known_hosts: known_hosts.to_path_buf(),
        private_key: None,
        command: None,
    }
}

fn connect(params: ConnectParams) -> (tokio::runtime::Runtime, Session) {
    let rt = tokio::runtime::Runtime::new().unwrap();
    let s = Session::start(&rt, params, 80, 24);
    (rt, s)
}

/// Screen text, one line per row, trailing spaces removed. Wide-char spacers are skipped.
fn screen_text(s: &Session) -> String {
    let mut buf = Vec::new();
    s.snapshot(&mut buf);
    let (cols, rows) = (buf[H_COLS] as usize, buf[H_ROWS] as usize);
    let mut out = String::new();
    for r in 0..rows {
        let mut line = String::new();
        for c in 0..cols {
            let i = HEADER_LEN + (r * cols + c) * CELL_LEN;
            if buf[i + C_FLAGS] & CELL_SPACER != 0 {
                continue;
            }
            line.push(char::from_u32(buf[i] as u32).unwrap_or('?'));
        }
        out.push_str(line.trim_end());
        out.push('\n');
    }
    out
}

/// Waits until the screen contains `needle`. Returns all event bits seen.
fn wait_for(s: &Session, needle: &str) -> i32 {
    let deadline = Instant::now() + Duration::from_secs(10);
    let mut seen = 0;
    while Instant::now() < deadline {
        if screen_text(s).contains(needle) {
            return seen;
        }
        seen |= s.wait_events(Duration::from_millis(100));
    }
    panic!("timed out waiting for {needle:?}. Screen:\n{}", screen_text(s));
}

/// Waits until `wait_events` reports `bit`.
fn wait_event(s: &Session, bit: i32) {
    let deadline = Instant::now() + Duration::from_secs(10);
    while s.wait_events(Duration::from_millis(100)) & bit == 0 {
        assert!(Instant::now() < deadline, "timed out waiting for event {bit}");
    }
}

/// Types a line, as the user would.
fn type_line(s: &Session, text: &str) {
    s.write(format!("{text}\r").into_bytes());
}

/// Answers the first-use host key question with "yes".
fn accept_host_key(s: &Session) {
    wait_for(s, "ED25519 key fingerprint is SHA256:");
    wait_for(s, "(yes/no)?");
    type_line(s, "yes");
    wait_for(s, "Permanently added '[127.0.0.1]:");
}

fn enter_password(s: &Session) {
    wait_for(s, "password:");
    type_line(s, PASSWORD);
}

#[test]
fn shell_session() {
    let port = start_server(AuthMode::Password, None);
    let kh = known_hosts_path("shell");
    let (_rt, s) = connect(params(port, &kh));

    accept_host_key(&s);
    wait_for(&s, "tester@127.0.0.1's password:");
    type_line(&s, PASSWORD);
    // The password must not be shown.
    assert!(!screen_text(&s).contains(PASSWORD));

    wait_for(&s, "PTY xterm-256color 80x24");
    assert_eq!(s.auth_method(), Some(AuthMethod::Password));
    wait_for(&s, "READY \u{65e5}\u{672c}");

    s.write(b"hello".to_vec());
    wait_for(&s, "ECHO hello");

    s.write(b"copy".to_vec());
    wait_event(&s, EVENT_CLIPBOARD);
    assert_eq!(s.take_clipboard(), "hello");

    s.resize(100, 30, 8, 16);
    wait_for(&s, "SIZE 100x30");

    s.write(b"exit".to_vec());
    // `wait_for` may already have taken the event.
    if wait_for(&s, "Exit status 7") & EVENT_CLOSED == 0 {
        wait_event(&s, EVENT_CLOSED);
    }
}

#[test]
fn known_host_is_not_asked_again() {
    let port = start_server(AuthMode::Password, None);
    let kh = known_hosts_path("known");
    {
        let (_rt, s) = connect(params(port, &kh));
        accept_host_key(&s);
        wait_for(&s, "password:");
        s.close();
    }
    let (_rt, s) = connect(params(port, &kh));
    wait_for(&s, "password:");
    assert!(!screen_text(&s).contains("authenticity"));
}

#[test]
fn rejected_host_key() {
    let port = start_server(AuthMode::Password, None);
    let kh = known_hosts_path("reject");
    let (_rt, s) = connect(params(port, &kh));
    wait_for(&s, "(yes/no)?");
    type_line(&s, "no");
    wait_for(&s, "Host key not accepted.");
    assert!(!kh.exists());
}

#[test]
fn changed_host_key() {
    let port = start_server(AuthMode::Password, None);
    let kh = known_hosts_path("changed");
    // A different key recorded for this host.
    let other = keys::public_key_line(&keys::generate_ed25519("old").unwrap()).unwrap();
    std::fs::write(&kh, format!("[127.0.0.1]:{port} {other}\n")).unwrap();
    let (_rt, s) = connect(params(port, &kh));
    wait_for(&s, "REMOTE HOST IDENTIFICATION HAS CHANGED!");
    wait_for(&s, "Host key not accepted.");
}

#[test]
fn wrong_password() {
    let port = start_server(AuthMode::Password, None);
    let kh = known_hosts_path("wrong");
    let (_rt, s) = connect(params(port, &kh));
    accept_host_key(&s);
    for _ in 0..3 {
        wait_for(&s, "password:");
        type_line(&s, "wrong");
    }
    wait_for(&s, "Error: permission denied");
    assert!(screen_text(&s).contains("Permission denied, please try again."));
}

#[test]
fn keyboard_interactive() {
    let port = start_server(AuthMode::KeyboardInteractive, None);
    let kh = known_hosts_path("kbd");
    let (_rt, s) = connect(params(port, &kh));
    accept_host_key(&s);
    wait_for(&s, "Use your token.");
    wait_for(&s, "Verification code:");
    type_line(&s, OTP);
    wait_for(&s, "READY");
}

#[test]
fn ctrl_c_cancels_password() {
    let port = start_server(AuthMode::Password, None);
    let kh = known_hosts_path("cancel");
    let (_rt, s) = connect(params(port, &kh));
    accept_host_key(&s);
    wait_for(&s, "password:");
    s.write(vec![0x03]);
    wait_for(&s, "Error: authentication cancelled");
}

#[test]
fn public_key_login() {
    let pem = keys::generate_ed25519("test@device").unwrap();
    let port = start_server(AuthMode::Password, Some(keys::public_key_line(&pem).unwrap()));
    let kh = known_hosts_path("pubkey");
    let (_rt, s) = connect(ConnectParams { private_key: Some(pem), ..params(port, &kh) });
    accept_host_key(&s);
    wait_for(&s, "READY");
    assert!(!screen_text(&s).contains("password:"));
    assert_eq!(s.auth_method(), Some(AuthMethod::Key));
}

#[test]
fn unknown_public_key_falls_back_to_password() {
    let authorized = keys::generate_ed25519("other").unwrap();
    let port = start_server(AuthMode::Password, Some(keys::public_key_line(&authorized).unwrap()));
    let mine = keys::generate_ed25519("mine").unwrap();
    let kh = known_hosts_path("fallback");
    let (_rt, s) = connect(ConnectParams { private_key: Some(mine), ..params(port, &kh) });
    accept_host_key(&s);
    enter_password(&s);
    wait_for(&s, "READY");
}

#[test]
fn startup_command() {
    let port = start_server(AuthMode::Password, None);
    let kh = known_hosts_path("command");
    let (_rt, s) = connect(ConnectParams { command: Some("tmux new -A -s main".into()), ..params(port, &kh) });
    accept_host_key(&s);
    enter_password(&s);
    wait_for(&s, "EXEC tmux new -A -s main");
    assert!(!screen_text(&s).contains("READY"));
}
