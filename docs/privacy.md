---
title: guiltty Privacy Policy
permalink: /privacy/
---

# guiltty Privacy Policy

Last updated: December 22, 2026

This policy is about **guiltty** (`jp.nmn.guiltty`), an SSH terminal app for
Android, developed by Kenichi Hidai.

## Summary

The developer does not collect any of your data. guiltty has no ads, no
analytics and no user accounts, and the developer runs no server for it.

## Data sent from your device

guiltty connects only to the SSH servers that you choose. To log in and to run
the terminal, it sends these to that server:

- your user name, and your password or other answers to the server's questions
- your SSH public key and a signature that proves you have the private key (the
  private key itself is never sent)
- what you type or paste in the terminal, mouse actions when the remote program
  asks for them, the window size, and the command set in "Run after login"

This data is encrypted with SSH. The people who run the server can see it, and
their own policies apply to it. To find the server, your device looks up its
name with the DNS service set on your device.

When you open a link in the terminal, it opens in another app, such as your
browser. The policy of that app and of the website applies.

## Data stored on your device

guiltty stores these in its private app storage:

- saved hosts: name, address, port, user name, "Run after login" command, the
  time of last use and the type of the last login
- your settings
- the SSH key pair made for this device. The private key is encrypted with a key
  held in Android Keystore
- the host keys of servers you trusted
- a report of an internal error, if one happened. It is shown to you at the
  next start and then deleted from storage. It is not sent to anyone, unless
  you copy it and send it yourself

Passwords are not saved. guiltty turns off Android's app backup, so this data is
not backed up to the cloud.

The public key has a comment with the model name of your device. You can see it
when you copy the public key.

## Clipboard

guiltty reads the clipboard when you paste. It writes to the clipboard when you
copy, and when a program on the server you are connected to asks for it
(OSC 52).

## Keeping and deleting data

The data stays on your device until you delete it. You can delete a saved host
or forget its host key in the hosts panel. To delete everything, clear the
app's storage in Android settings, or uninstall the app. The developer has no
copy of your data. For data on an SSH server, ask the people who run it.

## Google Play

If you install guiltty from Google Play, Google may collect data such as install
and crash statistics, and may show it to the developer. See the
[Google Privacy Policy](https://policies.google.com/privacy).

## Changes

Changes to this policy are published on this page, with a new date at the top.

## Contact

Kenichi Hidai: [hidai.apps@nmn.jp](mailto:hidai.apps@nmn.jp)
