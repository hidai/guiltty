//! SSH connection task. Runs on the tokio runtime, one per session.

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context, bail};
use russh::client::{self, AuthResult, KeyboardInteractiveAuthResponse};
use russh::keys::{self, HashAlg, PrivateKeyWithHashAlg, PublicKeyOrCertificate};
use russh::{ChannelMsg, Disconnect, MethodKind, MethodSet};
use tokio::sync::{Mutex, mpsc};

use crate::prompt::Prompter;
use crate::keys::key_type_label;
use crate::session::{AuthMethod, Command, ConnectParams, Shared};

const MAX_AUTH_TRIES: usize = 3;

struct Handler {
    host: String,
    port: u16,
    known_hosts: PathBuf,
    prompter: Prompter,
}

impl client::Handler for Handler {
    type Error = russh::Error;

    /// Trust on first use, like OpenSSH with `StrictHostKeyChecking ask`.
    async fn check_server_key(&mut self, key: &PublicKeyOrCertificate) -> Result<bool, Self::Error> {
        let key = key.public_key();
        let alg = key_type_label(&key.algorithm());
        let fp = key.fingerprint(HashAlg::Sha256);
        let p = &self.prompter;
        match keys::check_known_hosts_path(&self.host, self.port, &key, &self.known_hosts) {
            Ok(true) => Ok(true),
            Ok(false) => {
                p.print(&format!(
                    "The authenticity of host '{}' can't be established.\r\n\
                     {alg} key fingerprint is {fp}.\r\n",
                    self.host_label()
                ));
                let mut question = "Are you sure you want to continue connecting (yes/no)? ";
                loop {
                    match p.read_line(question, true).await.as_deref().map(str::trim) {
                        Some("yes") => break,
                        Some("no") | None => return Ok(false),
                        _ => question = "Please type 'yes' or 'no': ",
                    }
                }
                if let Err(e) = keys::known_hosts::learn_known_hosts_path(&self.host, self.port, &key, &self.known_hosts) {
                    p.print(&format!("Could not save the host key: {e}\r\n"));
                } else {
                    p.print(&format!(
                        "Permanently added '{}' ({alg}) to the list of known hosts.\r\n",
                        self.host_label()
                    ));
                }
                Ok(true)
            }
            Err(keys::Error::KeyChanged { .. }) => {
                p.print(&format!(
                    "\x1b[1;31m\
                     @@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@\r\n\
                     @    WARNING: REMOTE HOST IDENTIFICATION HAS CHANGED!     @\r\n\
                     @@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@@\x1b[0m\r\n\
                     Someone could be eavesdropping on you right now (man-in-the-middle attack)!\r\n\
                     It is also possible that the host key has just been changed.\r\n\
                     The {alg} key sent by '{}' has fingerprint {fp}.\r\n\
                     Host key verification failed.\r\n",
                    self.host_label()
                ));
                Ok(false)
            }
            Err(e) => {
                p.print(&format!("Could not read known hosts: {e}\r\n"));
                Ok(false)
            }
        }
    }
}

impl Handler {
    fn host_label(&self) -> String {
        if self.port == 22 { self.host.clone() } else { format!("[{}]:{}", self.host, self.port) }
    }
}

pub async fn run(params: ConnectParams, shared: Arc<Shared>, rx: mpsc::UnboundedReceiver<Command>) {
    let rx = Arc::new(Mutex::new(rx));
    let prompter = Prompter::new(shared.clone(), rx.clone());
    prompter.print(&format!("Connecting to {}@{}:{} ...\r\n", params.user, params.host, params.port));

    let end = match connect_and_run(&params, &shared, &prompter, &rx).await {
        Ok(Some(status)) => format!("Connection closed. Exit status {status}."),
        Ok(None) => "Connection closed.".to_string(),
        Err(e) => match e.downcast_ref::<russh::Error>() {
            Some(russh::Error::UnknownKey) => "Host key not accepted.".to_string(),
            _ => format!("Error: {e:#}"),
        },
    };
    shared.close_with(&end);
}

/// Returns the remote exit status, if the server sent one.
async fn connect_and_run(
    params: &ConnectParams,
    shared: &Arc<Shared>,
    prompter: &Prompter,
    rx: &Mutex<mpsc::UnboundedReceiver<Command>>,
) -> anyhow::Result<Option<u32>> {
    let config = Arc::new(client::Config {
        keepalive_interval: Some(Duration::from_secs(30)),
        nodelay: true,
        ..Default::default()
    });
    let handler = Handler {
        host: params.host.clone(),
        port: params.port,
        known_hosts: params.known_hosts.clone(),
        prompter: prompter.clone(),
    };
    // `run` still finds `russh::Error::UnknownKey` under this context.
    let mut handle =
        client::connect(config, (params.host.as_str(), params.port), handler).await.context("connect failed")?;

    let method = authenticate(&mut handle, params, prompter).await?;
    shared.set_auth_method(method);

    let channel = handle.channel_open_session().await?;
    let size = shared.size();
    channel
        .request_pty(true, "xterm-256color", size.cols as u32, size.rows as u32, size.pixel_w(), size.pixel_h(), &[])
        .await?;
    match &params.command {
        Some(command) => channel.exec(true, command.as_str()).await?,
        None => channel.request_shell(true).await?,
    }
    let (mut reader, writer) = channel.split();

    let mut rx = rx.lock().await;
    let mut exit_status = None;
    loop {
        tokio::select! {
            msg = reader.wait() => match msg {
                Some(ChannelMsg::Data { data } | ChannelMsg::ExtendedData { data, .. }) => shared.feed(&data),
                Some(ChannelMsg::ExitStatus { exit_status: s }) => exit_status = Some(s),
                Some(ChannelMsg::Eof | ChannelMsg::Close) | None => break,
                Some(_) => {}
            },
            cmd = rx.recv() => match cmd {
                Some(Command::Write(bytes)) => writer.data_bytes(bytes).await?,
                Some(Command::Resize(s)) => {
                    writer.window_change(s.cols as u32, s.rows as u32, s.pixel_w(), s.pixel_h()).await?
                }
                Some(Command::Close) | None => break,
            },
        }
    }
    let _ = handle.disconnect(Disconnect::ByApplication, "", "en").await;
    Ok(exit_status)
}

/// Tries the methods the server offers, asking the user in the terminal like OpenSSH.
/// Returns the method that worked.
async fn authenticate(
    handle: &mut client::Handle<Handler>,
    params: &ConnectParams,
    prompter: &Prompter,
) -> anyhow::Result<AuthMethod> {
    let user = params.user.as_str();
    let mut methods = match handle.authenticate_none(user).await? {
        AuthResult::Success => return Ok(AuthMethod::None),
        AuthResult::Failure { remaining_methods, .. } => remaining_methods,
    };

    if let Some(pem) = &params.private_key
        && methods.contains(&MethodKind::PublicKey)
    {
        let key = keys::decode_secret_key(pem, None)?;
        // Only used for RSA keys: the best SHA-2 hash the server accepts.
        let hash = handle.best_supported_rsa_hash().await?.flatten();
        let result = handle.authenticate_publickey(user, PrivateKeyWithHashAlg::new(Arc::new(key), hash)).await?;
        if succeeded(result, &mut methods) {
            return Ok(AuthMethod::Key);
        }
    }

    for attempt in 0..MAX_AUTH_TRIES {
        if attempt > 0 {
            prompter.print("Permission denied, please try again.\r\n");
        }
        let (result, method) = if methods.contains(&MethodKind::KeyboardInteractive) {
            (keyboard_interactive(handle, user, prompter).await?, AuthMethod::KeyboardInteractive)
        } else if methods.contains(&MethodKind::Password) {
            let prompt = format!("{user}@{}'s password: ", params.host);
            let Some(password) = prompter.read_line(&prompt, false).await else {
                bail!("authentication cancelled");
            };
            (handle.authenticate_password(user, password).await?, AuthMethod::Password)
        } else {
            bail!("no supported authentication method (server offers: {})", method_names(&methods));
        };
        if succeeded(result, &mut methods) {
            return Ok(method);
        }
    }
    bail!("permission denied")
}

/// On failure, updates `methods` to the ones the server still offers.
fn succeeded(result: AuthResult, methods: &mut MethodSet) -> bool {
    match result {
        AuthResult::Success => true,
        AuthResult::Failure { remaining_methods, .. } => {
            // Some servers send an empty list after a failure: keep the methods we know.
            if !remaining_methods.is_empty() {
                *methods = remaining_methods;
            }
            false
        }
    }
}

/// Shows the server's prompts (password, one-time code, ...) and sends the answers.
async fn keyboard_interactive(
    handle: &mut client::Handle<Handler>,
    user: &str,
    prompter: &Prompter,
) -> anyhow::Result<AuthResult> {
    let mut res = handle.authenticate_keyboard_interactive_start(user, None).await?;
    loop {
        match res {
            KeyboardInteractiveAuthResponse::Success => return Ok(AuthResult::Success),
            KeyboardInteractiveAuthResponse::Failure { remaining_methods, partial_success } => {
                return Ok(AuthResult::Failure { remaining_methods, partial_success });
            }
            KeyboardInteractiveAuthResponse::InfoRequest { name, instructions, prompts } => {
                for text in [&name, &instructions] {
                    if !text.is_empty() {
                        prompter.print(&format!("{}\r\n", text.replace('\n', "\r\n")));
                    }
                }
                let mut answers = Vec::with_capacity(prompts.len());
                for p in &prompts {
                    let Some(answer) = prompter.read_line(&p.prompt, p.echo).await else {
                        bail!("authentication cancelled");
                    };
                    answers.push(answer);
                }
                res = handle.authenticate_keyboard_interactive_respond(answers).await?;
            }
        }
    }
}

fn method_names(methods: &MethodSet) -> String {
    methods.iter().map(<&str>::from).collect::<Vec<_>>().join(", ")
}
