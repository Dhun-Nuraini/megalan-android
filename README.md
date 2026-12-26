# MegaLAN for Android

See PLAN.md for the phases and architecture.

Discovery, encrypted connection, contacts, one-to-one chat and file/folder transfers, matching the Windows app.
This replaces the earlier folders completely. Do not copy it over the old one.

## Run
1. Android Studio: File > Open > this folder. Let Gradle sync (needs Internet once). Decline upgrade prompts for now.
2. Right-click `app/src/test` > Run tests.
3. Plug in your phone (USB debugging on) and press Run.

## Check against the PC
- [ ] PC and phone on the same Wi-Fi; PC allowed through Windows Firewall
- [ ] Phone: tap "Add contact" on the PC; PC: accept it
- [ ] Repeat on a fresh install with the request sent from the PC
- [ ] Messages both ways; the phone shows "delivered"
- [ ] Close MegaLAN on the PC, send from the phone, reopen: the message arrives
- [ ] Lock the phone and send from the PC: a notification appears
- [ ] The PC shows the phone as online
- [ ] Block and unblock
- [ ] Phone to PC: a large file, then a folder; compare them on the PC
- [ ] PC to phone: the same; look in Downloads/MegaLAN/<contact>
- [ ] Turn Wi-Fi off mid-transfer, then on: it resumes
- [ ] Pause, resume, rename while uploading, cancel, retry
- [ ] Send the same file twice: Keep both / Replace appears

## Remote control (phone controls PC only)
The PC must approve the session, the screen view and then control. This phone declines any request to view or control it.

- [ ] Open the PC's chat, tap Remote, accept the call on the PC, approve viewing, choose a screen
- [ ] Tap Control and allow it on the PC
- [ ] Tap = click, hold = right click, one finger drag = drag, two fingers = scroll
- [ ] Zoom, "Move view", typing (US keyboard layout; other characters are skipped)
- [ ] Revoke or pause on the PC: the phone stops controlling
- [ ] Allow MegaLAN through Windows Firewall for UDP as well as TCP

## Chat features
- [ ] Reply, edit, delete for everyone, react, pin, forward: check each in both directions
- [ ] Typing indicator and status show on both sides

## Build without Android Studio (see BUILD-ON-GITHUB.md if the .github folder will not upload)
Push this folder (including `.github`) to a GitHub repository, open the Actions tab, and download `megalan-debug-apk`.

## Groups
- [ ] Create a group on the phone, add the PC, accept on the PC; then the other way round
- [ ] Messages, replies, reactions, files both ways
- [ ] Rename, make admin, remove, leave; both sides agree

## Voice notes
- [ ] Phone to PC and PC to phone (the phone asks for the microphone the first time)
- [ ] In a group, and in notes to yourself
- [ ] A note plays, and the waveform matches what was said

## Calls
- [ ] Call the PC (voice), then video; call the phone from the PC
- [ ] Mute, hold, speaker, camera on and off, flip
- [ ] Lock the phone and ring it: the call screen appears
- [ ] Allow MegaLAN through Windows Firewall for UDP as well as TCP

## Not yet
Open items (not built, so nothing here is claimed to work): joining PC-hosted group meetings (tiles, mixing), call recording,
chess draw offers, saved games and opening book, database encryption, release signing, chat folders, avatars,
group icons and permission editing. Screen sharing from the phone is written but not verified on a device.
Messages are in app-private storage but not separately encrypted yet.

Transfer limits: Android 10 or newer; up to 4000 items per folder; empty subfolders are not recreated on the phone;
receiving needs free space for about twice the file size.

## Status
Phases 1-6 reported working. Phase 7 (voice notes) has not been compiled or run.


## Android UI refresh (2026-12-22)
The Android shell now uses the Windows MegaLAN dark-blue visual language and a persistent
Home / Chats / Groups / Calls / Settings navigation bar. The launcher icon is based on the
Windows app artwork in `assets/megalan-1024.png` from the supplied desktop build.

This pass is a UI and branding update, not a claim that the current call implementation or
all earlier phases have been verified on a physical phone. See `PLAN.md` for the live roadmap
and the remaining phase 8-11 work.


## v0.11 hardening update
This iteration adds a tested directional remote-permission policy helper and tighter bounds on incoming encrypted media-frame reassembly. It also clarifies remote access rules in Privacy settings. It does **not** complete group calls/recording or chess; see `PLAN.md` for the honest phase status and remaining verification.


## Chess (v0.19)
- [ ] Games tab: play the computer at each level; the clock starts after White's first move
- [ ] Win and lose a game against it, then play again: it avoids the moves you beat it with
- [ ] Challenge the PC from a chat ("Chess" button) and from the Games tab; accept a challenge from the PC
- [ ] You are at the bottom of the board whatever colour you are; moves appear on both sides
- [ ] Resign, run out of time, and checkmate end the game on both sides

## v0.20 design
UI redesigned to match the Windows app (icons, bubbles, self chat, chess pieces). See PLAN.md section 10.

## v0.22 checklist (new, none of it compiled or run yet)
- [ ] Notification: "Exit" stops MegaLAN completely and removes the notification
- [ ] Home no longer shows call history
- [ ] Settings > Share MegaLAN > Share app file: the share sheet opens with MegaLAN.apk
- [ ] Send to a contact: an online contact receives MegaLAN.apk as a file
- [ ] Share with a phone nearby: QR 1 joins the hotspot, QR 2 opens the page, MegaLAN.apk downloads and installs
- [ ] Same Wi-Fi option: only QR 2 appears and works
- [ ] Chats: search finds messages in every chat and opens the chat
- [ ] Contacts: a blocked person appears under Blocked; Unblock removes the block
- [ ] Chat menu > Safety number matches the number on the other device
- [ ] Chess against the computer: a threefold repetition ends the game as a draw
- [ ] Settings: message notifications, previews and Do not disturb change what the notification shows

## v0.23 checklist (none of it compiled or run yet)
- [ ] Build passes on GitHub Actions (send the log if not)
- [ ] Call between two phones on the same Wi-Fi, in both directions
- [ ] Tap a message notification: the chat opens
- [ ] Photo / video: take, preview, send; thumbnails and players in chat on the receiving side
- [ ] Remote control in landscape: touchpad, keyboard, shortcuts, media against a PC
- [ ] Chess: Undo and New game
- [ ] Remove contact from the list and from the chat menu
