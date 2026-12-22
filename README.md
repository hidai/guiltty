<p align="center">
  <img src="docs/icon.svg" alt="guiltty icon" width="160" height="160">
</p>

<h1 align="center">guiltty</h1>

<p align="center">
  <b>The desktop Linux terminal, on Android.</b>
</p>

<p align="center">
  <img alt="Android 13+" src="https://img.shields.io/badge/Android-13%2B-3DDC84?logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white">
  <img alt="Rust" src="https://img.shields.io/badge/Rust-000000?logo=rust&logoColor=white">
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/license-MIT-blue"></a>
</p>

guiltty is a simple SSH terminal for Googlebook (Android laptop), made for a
physical keyboard and a mouse or touchpad. It should feel like xterm or
gnome-terminal: open it and you get a terminal ready for typing, and nothing
else.

## Features

- **The screen is the terminal.** No extra-keys bar, no floating buttons.
  Use tmux for panes.
- **Physical keyboard first.** Ctrl, Alt and function keys reach the remote
  program.
- **Japanese input works.** Preedit text is drawn at the cursor, and the IME
  candidate window opens next to it. Ctrl-C, Esc and arrows are never eaten
  by the IME.
- **xterm compatible.** `TERM=xterm-256color`, truecolor, alternate screen,
  bracketed paste, mouse reporting (SGR 1006), scrollback.
- **Clipboard from the remote side (OSC 52)**, so copy in tmux or vim reaches
  the Android clipboard.
- **Links.** Ctrl+click opens OSC 8 hyperlinks and plain `http(s)://` URLs.
- **Clean text.** Bundled Noto Sans Mono. Box drawing, block elements,
  braille and Powerline arrows are drawn without a font, so lines join with
  no gaps. Wide characters always fit the cell grid.
- **SSH.** Public key login with a key made for this device (Ed25519, stored
  encrypted with Android Keystore), password and keyboard-interactive login.
  Host keys are checked like OpenSSH (trust on first use). Questions such as
  "yes/no" and passwords are asked inside the terminal, not in dialogs.

## Requirements

- Android 13 (API 33) or later
- arm64-v8a or x86_64
- A physical keyboard. The soft keyboard should work, but it is not the
  target.

## Usage

On the first start, the hosts panel opens. Type `user@host[:port]` and press
Enter to connect; the host is saved. Next time, guiltty connects to the last
host at once.

Each tab is one connection. To connect to another host, or once more to the
same one, click "+" after the tabs (or press Ctrl+Shift+T) and choose the
host: it opens in a new tab.

To log in with a key, copy the public key with "⋮" (top right) → Copy public
key, and add it to `~/.ssh/authorized_keys` on the server.

Tip: edit the host (menu in the hosts panel) and set "Run after login" to a
command such as `tmux new -A -s main`. When Android stops the app in the background, press Enter to
reconnect, and tmux keeps your work.

### Keyboard

| Key | Action |
|---|---|
| Ctrl+Shift+C / Ctrl+Shift+V | Copy / paste |
| Ctrl+Shift+T (or Ctrl+Shift+O) | New tab: choose a host |
| Ctrl+Shift+W | Close tab |
| Ctrl+Shift+N | New window |
| Ctrl+Shift+PageUp / Ctrl+Shift+PageDown | Previous / next tab |
| Ctrl+= / Ctrl+- / Ctrl+0 | Font size larger / smaller / reset (this window only) |
| Shift+PageUp / Shift+PageDown | Scroll back / forward |

### Mouse and touchpad

| Action | Result |
|---|---|
| Drag | Select text |
| Double click / triple click | Select a word / a line |
| Ctrl+drag | Select a block |
| Ctrl+click | Open a link |
| Middle click | Paste the last selection |
| Right click | Context menu |
| Wheel | Scroll, or send to the remote program when it asks for mouse events |
| Shift + any of the above | Always local selection, even when the remote program uses the mouse |

## Build

Tools, including Rust, are managed with [mise](https://mise.jdx.dev)
(`mise.toml`). Keep the Rust version and targets there the same as in
`core/rust-toolchain.toml`.

A C compiler and linker are also needed to build `cargo-ndk` and run the Rust
tests. On Debian: `sudo apt install build-essential`.

```sh
mise install
android --no-metrics sdk install platforms/android-36 build-tools/36.0.0 platform-tools ndk/30.0.16248370
./gradlew assembleDebug    # also builds core/ with cargo-ndk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Rust tests (including an SSH test against an in-process server):

```sh
cd core && cargo test
```

## How it works

```
+----------------------------+      +------------------------------+
| Android UI (Kotlin)        |      | Core (Rust, via JNI)         |
|  - TerminalView (Canvas)   | <--> |  - VT engine:                |
|  - IME (InputConnection)   |      |    alacritty_terminal        |
|  - Keys / mouse            |      |  - SSH: russh                |
|  - Hosts panel, header     |      |                              |
+----------------------------+      +------------------------------+
```

- `core/`: Rust. VT engine ([alacritty_terminal](https://crates.io/crates/alacritty_terminal)),
  SSH ([russh](https://crates.io/crates/russh)) and the JNI API. SSH data goes
  to the parser without crossing JNI.
- `app/`: Kotlin. `TerminalView` (drawing, keys, IME), panels and windows.
- `tools/make-fonts.sh`: makes the bundled fonts (Noto Sans Mono Regular and
  Bold).

More details are in [docs/DESIGN.md](docs/DESIGN.md).

## Privacy

guiltty collects no data. See the [privacy policy](docs/privacy.md).

## License

[MIT](LICENSE). The bundled Noto Sans Mono font is under the
[SIL Open Font License](app/src/main/assets/fonts/NotoSansMono-OFL.txt).
