# Design: A Simple SSH Terminal for Googlebook

Status: draft

## 1. Concept

**"The desktop Linux terminal, on Android."**

A terminal app for Googlebook (Android laptop), used with a physical keyboard
and a mouse or touchpad. It should feel like xterm or gnome-terminal.
When you open it, you get a terminal ready for typing, and nothing else.

The app is an SSH client only. Any host reachable by SSH is a target:
other PCs, servers, and so on.

### Principles

1. **The screen is the terminal.** No extra-keys bar, no floating buttons,
   no toasts, no banners, no tabs (use tmux).
   Short feedback (for example "Copied") is a small label in the corner of
   the terminal that fades out.
2. **Physical keyboard first.** All Ctrl / Alt / function keys reach the
   remote program. The soft keyboard should work, but it is not the target.
3. **Japanese input works out of the box.** IME support is part of the core
   design, not an add-on.
4. **xterm compatible, with a few modern additions.** `TERM=xterm-256color`
   must just work.
5. **Few settings.** Good defaults over options.

### Non-goals

- Phone portrait layout.
- Local shell, package manager, or Linux environment inside the app
  (no Termux-like features).
- Plugins, theme store, AI features, or other extras.
- Serial, Telnet, Mosh (maybe later, not now).

## 2. Architecture

```
+----------------------------+      +------------------------------+
| Android UI (Kotlin)        |      | Core (Rust, via JNI)         |
|  - TerminalView (Canvas)   | <--> |  - VT engine:                |
|  - IME (InputConnection)   |      |    alacritty_terminal        |
|  - Keys / mouse           |      |  - SSH: russh                |
|  - Hosts panel, header    |      |  - Session = SSH channel     |
+----------------------------+      |    + terminal state          |
                                    +------------------------------+
```

- **Rust core.** `alacritty_terminal` is a mature VT engine. Other apps
  already use it as a library (for example, the Zed editor).
  `russh` is a pure Rust SSH library. Both live in one Rust crate, built
  with `cargo-ndk`, so SSH data goes to the parser without crossing JNI.
- **Kotlin UI.** It draws a snapshot of the grid (cells, colors, cursor,
  selection) that the core gives through JNI. It sends input bytes and
  resize events back to the core.
- **Rendering.** Start with a custom `View` + `Canvas` + glyph cache.
  Move to GPU rendering only if we measure a real problem.
- **Session lifetime.** No foreground service for now. If Android stops the
  app in the background, the user reconnects with Enter; tmux keeps the work.
  Add a foreground service only if this is a real problem.

## 3. Japanese input (IME)

Most Android terminals use `InputType.TYPE_NULL`. This turns off IME
composition, so Japanese input does not work. We do it like this:

- Implement our own `InputConnection` (`BaseInputConnection` subclass).
- **Preedit inline**: `setComposingText` draws the composing text at the
  cursor, over the grid, with an underline (like gnome-terminal).
  Nothing goes to the remote side until `commitText`.
- **Candidate window position**: report the cursor rectangle with
  `CursorAnchorInfo`, so the IME candidate window appears next to the
  cursor.
- **Key routing**:
  - While composing: all keys go to the IME.
  - Not composing: keys are handled by us and encoded as xterm sequences.
    Ctrl-C, Esc, arrows, and so on must never be eaten by the IME.
  - IME toggle keys (Hankaku/Zenkaku, Henkan, Muhenkan, Ctrl+Space) are left
    to the system IME.
- **Character width**: use Unicode East Asian Width. "Ambiguous" chars are
  1 cell by default (same as most modern Linux setups). This can be changed
  in settings.
- **Fonts**: ship Noto Sans Mono, 13sp: the same default as the ChromeOS
  Terminal, and close to Droid Sans Mono used by the Googlebook Terminal.
  Japanese and missing symbols come from the system fonts (Noto Sans CJK JP).
  Every glyph is fitted into the cell grid (1 or 2 cells wide), so columns
  never shift.
- **Drawn without a font**: box drawing, block elements, braille and
  Powerline arrows, so lines join across cells with no gaps.
- Later: more fonts as Android downloadable fonts (Google Fonts), like the
  ChromeOS Terminal offers web fonts, and fonts loaded from a file.

## 4. Input and window behavior

Shortcuts follow gnome-terminal:

| Key | Action |
|---|---|
| Ctrl+Shift+C / V | Copy / paste |
| Ctrl+Shift+O | Hosts panel |
| Ctrl+Shift+N | New window |
| Ctrl+Shift+F | Search scrollback |
| Ctrl+= / Ctrl+- / Ctrl+0 | Font size larger / smaller / back to the size in settings (this window only) |
| Shift+PageUp / PageDown | Scroll |

Mouse and touchpad:

- Drag to select. Double click selects a word, triple click selects a line.
  Ctrl+drag selects a block. Ctrl+click without a drag opens a link.
- Middle click pastes the last selection (we keep our own "primary
  selection", because Android has none).
- With "Copy on select" in the settings, a selection also goes to the clipboard.
- Right click opens a small context menu.
- Wheel scrolls the scrollback. When the remote program asks for mouse
  events (SGR 1006 mode, used by vim and tmux), we send events to it instead.
  Shift + mouse always does local selection.

Window:

- Follows free-form window resize at once (sends SSH window-change).
- Multiple windows (multi-instance activity), each with its own session.
  The first window connects to the last used host. Another window (Ctrl+Shift+N
  or "New window" in the system menus) starts with the hosts panel. A window
  that Android recreated connects to its own host again.

## 5. Terminal features

Required (MVP):

- xterm-256color, truecolor, bold / italic / underline / inverse
- Alternate screen, scroll regions, bracketed paste
- Mouse reporting (X10, SGR 1006)
- Scrollback (default 10,000 lines)
- Unicode: wide chars, combining chars, emoji
- OSC 52: remote program can set the clipboard (write only). Needed so that
  copy in tmux reaches the Android clipboard.

Modern additions (after MVP):

- OSC 8: hyperlinks (Ctrl+click opens)
- OSC 133: prompt marks, jump to previous / next command
- DEC mode 2026: synchronized output
- Scrollback search

Not planned for now: kitty keyboard protocol, images (sixel, kitty
graphics), ligatures.

## 6. SSH

- Auth: public key (Ed25519, RSA) and password. Keys can be generated in the
  app or imported. Private keys are encrypted with a key from Android
  Keystore.
- Host keys: trust on first use, stored in a known_hosts file. A changed host
  key blocks the connection with a clear message.
- Questions before the shell starts (host key yes/no, password, one-time
  codes from keyboard-interactive) are asked inside the terminal, like the
  `ssh` command. No dialogs for them.
- Hosts: name, host, port, user, optional command to run after login (for
  example `tmux new -A -s main`). Saved as JSON in app storage; edited only
  in the app.
- **Start-up**: opening the app connects to the last host at once. On the
  first start, the hosts panel is open.
- **Hosts panel** (GUI, terminal colors): opened from the host button in the
  window header, or Ctrl+Shift+O. A field for `user@host[:port]` (connects
  and saves the host), the saved hosts (type to filter, Up / Down, Enter),
  and a menu per host: edit, forget host key, delete.
- **Window header**: in desktop windowing it is drawn inside the caption bar
  next to the system buttons, so the terminal keeps all its space. It shows
  the host button ("home ▾") and the address. It is light, like the system
  caption bar of other apps. In a window without keyboard focus the header
  text is grey and the cursor is a hollow box.
- **The device key is always visible**: the hosts panel shows "SSH key for
  this device" with its fingerprint and a "Copy public key" button, and
  each host shows how its last login worked ("key" or "password").
- **Disconnect**: shown inside the terminal as plain text, like
  `[Connection closed. Enter: reconnect · Ctrl+Shift+O: hosts]`. No dialogs.
- Later: agent forwarding, port forwarding, jump hosts.
- Later: connecting to the Googlebook Linux VM through localhost
  (sshd in the VM + port forwarding). Not needed for the first version.

## 7. Settings

- A small settings panel: font, font size, line spacing, copy on select, color scheme. It looks like the
  hosts panel and opens at the same place, from "Settings…" in the hosts
  panel or in the context menu. Changes are saved at once and all windows
  show them at once; there is no "Save" button.
- Saved as JSON (`settings.json`) in app storage, like the hosts.
  Unknown or bad values fall back to the defaults.
- Font size: the size for all windows. Ctrl+= / Ctrl+- change one window
  only and are not saved; Ctrl+0 goes back to the size in settings.
  A change in settings resets the size of every window.
- Line spacing: 0.80 to 2.00, in steps of 0.05; 1.00 is the font's own line
  height. Space is added or taken away equally above and below the text.
  Below 1.00, tall glyphs (accents, emoji) can reach into the next row; they are
  not cut, because all backgrounds are drawn before the text.
- Copy on select: off by default. When on, text selected with the mouse also
  goes to the clipboard when the button is released, like Ctrl+Shift+C.
- Done: font size, line spacing, copy on select. Not yet: font, color scheme.
- Built-in color schemes: a light and a dark one, plus a few well-known
  palettes.
- Later: export / import of all settings as one text file (TOML), so they
  can be kept with dotfiles.

## 8. Milestones

- **M0: Spike** (check the risky parts first)
  - Build the Rust core for Android, call it from Kotlin.
  - Draw a grid, connect with SSH (password), run `vim` and `htop`.
  - Japanese input: preedit, candidate window position, Ctrl keys not eaten
    by the IME, on Googlebook with a physical keyboard.
- **M1: Daily use for myself**
  - Key auth, known_hosts, hosts panel, copy / paste, OSC 52, mouse,
    scrollback, shortcuts, fonts.
- **M2: Polish**
  - OSC 52 / 8 / 133, search, synchronized output, multi-window,
    reconnect, settings export.
- **M3: Play Store**
  - License, privacy policy, review of key storage, foreground service type
    and its justification for Play policy.

## 9. Open questions and risks

- Do IMEs on Googlebook (Gboard and others) behave well with a custom
  `InputConnection` and a physical keyboard? Some IMEs send key events,
  others send text. Test with more than one IME.
- Does `alacritty_terminal` expose all we need (selection, search, hyperlinks,
  prompt marks)? If not, we may need to keep a small patch or fork.
- Canvas rendering speed on large windows with fast output.
