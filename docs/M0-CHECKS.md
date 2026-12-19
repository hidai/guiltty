# M0 checks on a real Googlebook

Manual checks for the M0 spike. Do them with a physical keyboard, using Gboard
and at least one other Japanese IME.

- [ ] Connect with password; run `vim`, `htop`, `less`
- [ ] Japanese: preedit shows at the cursor; candidate window opens next to it
- [ ] Commit sends the text once (no lost or doubled characters)
- [ ] Ctrl-C, Esc, arrows, Tab reach the remote side when not composing
- [ ] Hankaku/Zenkaku and other IME keys still switch input mode
- [ ] Test `IME_NO_SUGGESTIONS` in `TerminalView.kt` both ways
- [ ] Window resize updates `stty size`
- [ ] Font zoom (Ctrl+= / Ctrl+- / Ctrl+0), paste (Ctrl+Shift+V), wheel scroll
