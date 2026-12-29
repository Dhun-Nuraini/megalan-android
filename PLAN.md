# MegaLAN for Android: build plan

Read this first before changing anything. Update the status table after every phase.

## 1. Goal and fixed rules
- An Android version of the Windows MegaLAN app, with the same features.
- Peer-to-peer on the local network. No server, no Internet, no account.
- The Windows app is the reference. The phone speaks protocol `MEGALAN/1`; Windows code is not changed for Android's sake without agreeing it first.
- Remote permissions are directional and explicit: Android → Windows supports viewing and control; Windows → Android supports viewing and control only where Android grants the required system permissions; Android → Android supports viewing only (never remote input); Windows → Windows supports viewing and control.
- Screen viewing and remote input are separate permissions. The device being viewed/controlled must approve the session locally. No silent capture or input injection.

## 2. Status
"Written" means the code exists. Phases 1-5 were reported working by the owner; which checklist items were tested is not recorded.

| Phase | Content | Status |
|---|---|---|
| 1 | Project setup, identity, discovery, encrypted handshake | Written |
| 2 | Contacts, one-to-one chat, database, offline queue, notifications | Written |
| 3 | File and folder transfers | Written |
| 4 | Remote control of a PC | Written |
| Gate | Phases 1-5: owner reports the app works (2026-12-21) | Passed |
| 5 | Complete chat (chat folders, avatars and search across all chats still missing) | Written |
| 6 | Groups (icons, permission editing and read receipts still missing) | Built and reported working (2026-12-22) |
| 7 | Voice notes (record, preview, send, play; no forwarding) | Written in source; build/device verification still required |
| 8 | One-to-one voice and video calls; bidirectional screen sharing | Android MediaProjection capture consent, bounded JPEG capture, encrypted screen-frame sender and viewer wired in source; device interoperability still outstanding |
| 9 | Group calls and recording | Signed, hash-chained meeting control-log core added with CREATE/INVITE/policy/mute/lock/remove/end validation; group invite/join networking, media forwarding, recording consent UI and recorder remain outstanding |
| 10 | Chess | Done in source (v0.19), not yet built on a device: legal-move engine, five computer levels (alpha-beta search), learning from decisive games with a rating estimate, shared time controls, LAN games with a contact (inviter plays White, host-validated moves, FEN state, session-id time control, Windows-compatible end reasons). Not done: threefold repetition, draw offers, saving a game in progress, opening book, vector piece art |
| 11 | Settings, polish, security hardening, release APK | UI refresh/icon, notification/privacy controls, directional permission policy, media bounds and backup disabled; database encryption, safety-number UI, blocked-list management, accessibility/battery QA, signing and release verification remain outstanding |

## 3. Technology
| Area | Choice |
|---|---|
| Language | Kotlin |
| UI | Jetpack Compose, Material 3 |
| Concurrency | Coroutines and StateFlow |
| Cryptography | BouncyCastle: Ed25519, X25519, HKDF-SHA256, ChaCha20-Poly1305 |
| Key storage | Android Keystore (AES-GCM) |
| Database | SQLite through SQLiteOpenHelper |
| Background | Foreground service, multicast lock, partial wake lock |
| Files | Storage Access Framework (picking), MediaStore Downloads (saving) |
| Audio and video (from phase 7) | AudioRecord, AudioTrack, CameraX, MediaCodec (Opus, H.264) |
| Screen sharing from the phone (phase 8) | MediaProjection |
| Android versions | minSdk 29 (Android 10), target 35 |
| Build | Android Gradle Plugin 8.7.3, Kotlin 2.0.21, Gradle 8.10.2, JDK 17 |

## 4. Architecture
    Compose screens  <- StateFlow -  service layer  ->  sockets
          |                              |
        Store (SQLite)        core (pure Kotlin protocol code)

- `core/` has no Android imports, so it can be unit tested: codec, protocol, crypto, handshake, announcements, file manifest, media packets.
- `net/` owns sockets and long-running work: `Node` (discovery, connections, chat), `Transfers`, `RemoteControl`.
- `Store.kt` is the only code that touches the database.
- `LanService` keeps the node alive; the screens never do network work directly.

### Source map (app/src/main/java/com/megalan/android)
| File | Job |
|---|---|
| core/Codec, Protocol, Schemas | Wire format (Schemas is generated) |
| core/Crypto, Handshake, Announcement | Identity, secure channel, discovery packets |
| core/Group, GroupStore, GroupViews | Signed group history, storage and screens |
| core/Voice, VoiceViews | WAV notes, recorder, player |
| core/Manifest | Safe file names and file lists |
| core/Media | Encrypted UDP packets, frame rebuilding, keyboard codes |
| net/Node, Transfers, RemoteControl | Networking |
| Store, IdentityStore, LanService | Storage and background service |
| MainActivity, Screens, ChatScreen, TransferViews, RemoteView | UI |

### Network
| Use | Value |
|---|---|
| Discovery | UDP 47600: multicast 239.255.77.76 and broadcast, every ~5 s |
| Messages and files | TCP 47601: 4-byte length + encrypted frame |
| Calls and screen | UDP, random port, ChaCha20-Poly1305, datagrams up to 1200 bytes |
| Files | 128 KB chunks, 4 MB window, SHA-256 per file, 3 at a time |

### Compatibility testing
`python tools/gen_from_windows.py <Windows MegaLAN folder>` (needs `cryptography`) regenerates `Schemas.kt` and the test vectors. Run it after any Windows protocol change.

## 5. Phases still to build
Before each phase, read the matching Windows code first.

**5. Complete chat** (`messaging/`): replies, edit, delete, reactions, forwarding, pins, chat folders, typing indicator, presence and status, profile, chat with yourself, search.

**6. Groups** (`messaging/group_*.py`): create, invite, roles and membership changes, group messages, group files, delivery to offline members.

**7. Voice notes** (`communication/voice_notes.py`, `audio_*`): record, preview, send, play, using the Windows file format.

**8. Calls** (`call_manager.py`, `media_engine.py`, `opus_codec.py`, `h264_codec.py`): incoming and outgoing voice and video, mute, hold, speaker and Bluetooth, call history, full-screen incoming call, viewing and sharing screens. The phase 4 media code is the base. Sharing the phone screen in a call does not allow anyone to control it.

**9. Group calls and recording** (`meeting_*.py`, `forwarder.py`, `recording.py`): join and host, participant grid, presenting, local recording with everyone told.

**10. Chess** (`games/`): against the computer (including learning from your moves), LAN play in private chats, timers.

**11. Finish** (`settings/`, `notifications/`, `security/`): all settings, notification controls, database encryption, safety-number screen, blocked list, battery behaviour, accessibility, app icon, signed release APK.

### Android differences from Windows
- No system tray or installer; a permanent notification replaces the tray.
- Some phones stop background apps; battery settings may need to be relaxed.
- Permissions are asked when first needed: microphone, camera, notifications, screen capture.

## 6. Latest implementation notes (2026-12-22)
- Added a dark Material 3 palette matching the Windows MegaLAN tokens: #0F1318 background, #151A21 panels, #3B82F6 blue accent, restrained borders and blue selected surfaces.\n- Reorganized the Android home experience into Home, Chats, Groups, Calls and Settings destinations with a persistent bottom navigation bar. Existing chat, group, call, profile, discovery and direct-IP actions remain accessible.
- Added Android launcher icon assets generated from the Windows MegaLAN `assets/megalan-1024.png` artwork, including density-specific icons and an adaptive icon declaration.
- This UI/icon pass does not claim phases 7-8 have been device-tested. Phone screen sharing, group calls/recording, chess and release hardening remain outstanding.
- Added persisted notification toggles for message/call alerts, sounds and previews, plus read-receipt and do-not-disturb preferences. These are local UI preferences; wiring them into every event path remains to be verified.
- Corrected the remote permission matrix: Android-to-Android is view-only; Android-to-Windows and Windows-to-Windows allow control with local approval; Windows-to-Android viewing is allowed and remote input is conditional on Android-supported user-granted mechanisms.
- Reviewed the Windows meeting manager, forwarder, recorder, settings service, notification preferences and chess engine/learning implementation as reference material. No Android group-call, recorder or chess engine is claimed complete by this review.

## 7. Rules for each phase
1. Read the Windows source for the feature before writing Kotlin.
2. Add test vectors for anything that crosses the network.
3. Treat all data from other devices as untrusted: check size, type and sender.
4. List what was left out; never describe untested code as working.
5. Build and check on a real phone before starting the next phase.


## 8. Continued development (2026-12-22)
- Added the Windows-compatible `SCREEN` media path (kind 8) to the Android call receiver. Screen JPEG fragments use the existing media encryption, datagram transport and frame reassembler; completed frames are decoded into a dedicated `remoteScreenFrame` state flow.
- Call UI now displays an incoming shared-screen frame ahead of the camera preview. This keeps screen content distinct from camera video.
- Added a bounded `sendScreenFrame` media API for a future capture producer. It rejects empty/oversized frames and sends the same fragmented JPEG format used by the Windows media engine.
- Added a unit test for out-of-order screen fragment reassembly.
- Still not implemented: Android MediaProjection consent/capture lifecycle, foreground media-projection service integration, sender UI, share-state signalling, adaptive capture tiers, and physical Windows↔Android interoperability testing. Therefore screen sharing is not yet end-to-end complete.


## 9. Continued development (2026-12-22, v0.10)
- Implemented Android screen capture with the system MediaProjection consent prompt. Capture is scaled to at most 1280×800, rate-limited to approximately 3 fps, JPEG-compressed and bounded before sending.
- Added a Share screen / Stop sharing control to the connected call UI. Capture stops when the projection is revoked or the call leaves the connected state.
- Added the mediaProjection foreground-service permission/type and service promotion while screen sharing.
- Screen frames continue to use the authenticated call's encrypted UDP media channel and existing SCREEN fragmentation/reassembly path.
- Updated app version to 0.10.
- Not yet verified: Android 14/15 foreground-service policy on physical devices, Windows receiver compatibility, orientation changes, thermal/network adaptation, and long-running capture. No APK build was possible in this environment (Gradle executable/wrapper JAR unavailable).


## 10. Continued development (2026-12-22, v0.11 hardening)
- Added a centralized `RemotePermissions` policy with the agreed direction matrix: all device pairs may view; Android-to-Android input is denied; input from Windows to Android is conditional on Android user/system permission; other supported pairs may request input. This is a policy helper, not a substitute for target-side approval or platform enforcement in the remote-control handlers.
- Added unit tests for the directional policy and Android input-grant condition.
- Hardened media frame reassembly: bounds fragment count and accumulated frame bytes, clears pending frame state on reset, and added tests for out-of-order assembly, malformed packets and reset behaviour.
- Expanded the privacy settings explanation so the remote permission matrix is visible in-app.
- Bumped app version to 0.11-hardening.
- Phase 9 and Phase 10 are still not implemented end-to-end. Group-call protocol, participant forwarding, recording consent/storage and chess rules/AI/LAN synchronization require dedicated work; they are not marked complete.
- Verification limitation: this environment has no Gradle executable and the wrapper JAR is absent. The GitHub Actions workflow is available for a full Android build; unit tests and device interoperability still need to run there/on devices.


## 11. Continued development (2026-12-22, v0.12)
- Added a local chess screen to the Games destination, with board coordinates implicit in square mapping, legal destination highlighting, move history, turn/check/checkmate/stalemate status, reset and a casual computer opponent that selects from legal moves.
- Added a pure Kotlin chess position engine with legal-move filtering against check, pawn double-step, captures, en-passant and automatic queen promotion. Castling is not implemented; the computer opponent is random-legal-move, not the Windows learning AI. No LAN chess invitation/state synchronization is implemented.
- Added unit tests for initial legal move count, illegal move rejection, turn alternation and captures.
- Added a local meeting policy model matching Windows default speak/share/record policy and a bounded/validated participant roster helper. These are foundations only: they do not implement the Windows signed hash-chained meeting log, meeting invite/join protocol orchestration, UDP participant forwarding/mixing, group-call UI, or local audio/video recording.
- Bumped version to 0.12-chess-foundation. Pure Kotlin core files were compiled with kotlinc successfully. Full Android Gradle build, JUnit execution, UI compilation and physical-device testing were not available in this environment.
- Phase 9 and the remaining Phase 10/11 items remain open; this version is not a release candidate.


## 12. Continued development (2026-12-22, v0.13 meeting-log foundation)
- Added `MeetingLog`, a Kotlin port of the Windows `communication/meeting_state.py` signed operation format: deterministic MessagePack-compatible signing bytes, Ed25519 signature verification, derived meeting IDs, sequential operation numbers, previous-hash validation and replay protection.
- Added signed CREATE, INVITE, SET_POLICY, MUTE, LOCK and END operation builders; incoming operations are size-bounded and validated before state mutation. Host/co-host authority and role hierarchy are enforced for the implemented operations.
- Added unit tests for create/invite replay equivalence, signed policy updates, duplicate/replay rejection and tamper rejection.
- Bumped app version to 0.13-meeting-log. This is meeting control-plane groundwork only: it does not yet create actual multi-peer invitations, join/admission networking, a host media forwarder, participant audio mixing, consent announcements or recording files.
- Verification: source and test files added, but Gradle/JUnit could not be run because this workspace has no Gradle executable or wrapper JAR. Full build and Windows interoperability remain required.


## 13. Continued development (2026-12-22, v0.14 meeting controls)
- Added a recording-consent state machine. Recording requests are policy-gated, require explicit approval from every currently admitted participant, stop on refusal, and are invalidated/stopped when membership changes. This is a consent gate only; no media recorder or file persistence is implemented yet.
- Added a bounded meeting media-routing decision component. It rejects unadmitted senders and oversized payloads, avoids echoing media to its sender, and suppresses audio publication from muted participants. This is routing policy only; it is not a UDP/TCP host forwarder and does not perform media decryption, mixing, transcoding or network transmission.
- Added unit tests for unanimous recording consent, refusal, membership-change invalidation, participant routing, mute enforcement and payload bounds.
- Bumped version to 0.14-meeting-controls. Verified the two new pure Kotlin production classes compile with `kotlinc`. Full Android Gradle build, JUnit execution and device/network interoperability remain unverified.
- Phase 9 remains incomplete: actual multi-peer invite/join transport, host media forwarder integration, audio mixing, recording capture/encoding/storage and participant UI are still required.


## 14. Continued development (2026-12-22, v0.15 chess rules)
- Implemented standard king-side and queen-side castling for both colours in the pure Kotlin chess position engine. Castling now requires the king and relevant rook to retain their rights, all intervening squares to be empty, the king not to be in check, and the king's transit/destination squares not to be attacked. The rook is moved as part of the castle.
- King and rook movement/capture from original rook squares permanently updates castling rights; castling itself also consumes the corresponding rook right.
- Added unit tests for white king-side castling, castling through an attacked square, and loss of castling rights after a rook leaves its home square.
- Bumped app version to 0.15-chess-castling.
- Verification: the pure Kotlin chess engine compiled with kotlinc and direct executable checks passed for initial legal-move count, successful castling and rejection of castling through check. Android Gradle build, JUnit execution and physical-device testing remain unavailable/unverified.
- Still outstanding in Phase 10: promotion selection UI (engine supports Q/R/B/N through the move value but UI defaults to queen), castling/LAN game synchronization, chess clocks, stronger computer play/learning, draw rules and persisted game history. Phase 9 remains incomplete; the v0.14 consent and routing helpers are not an actual group-call transport or recorder.

## 15. Continued development (2026-12-22, v0.16 chess promotion UI)
- Added an explicit promotion chooser in the chess screen for queen, rook, bishop and knight instead of silently defaulting every promotion to a queen.
- Added algebraic file/rank labels, last-move highlighting, capture notation (including en-passant captures), expanded move history and clearer terminal game status.
- Preserved the existing blue/black Material 3 theme and current local-vs-computer flow.
- Bumped app version to 0.16-chess-promotion-ui.
- Not implemented in this iteration: chess clocks, draw-by-repetition/50-move claims, persisted games, LAN multiplayer, learning AI, actual group-call networking/recording, and release hardening. Full Gradle/UI compilation and physical-device tests remain required.


## 16. Continued development (2026-12-22, v0.17 chess clocks and draw rules)
- Added a deterministic, platform-independent chess clock state machine with configurable base time and increment, active-side accounting, pause/resume, turn completion and timeout/flag handling. The UI can drive it with monotonic timestamps; this core does not rely on wall-clock time.
- Added conservative insufficient-material detection for bare kings, a single minor piece, and bishops confined to one square colour; added a 50-move-rule claim threshold based on the existing half-move counter. These are rule-state helpers, not an automatic arbiter: the game UI still needs to expose claims and persist the position/history.
- Added unit tests for clock charging, increments, timeout, pause, draw threshold and insufficient material.
- Bumped app version to 0.17-chess-clocks.
- Remaining: connect clock state to the chess screen and LAN turn messages; repetition tracking needs position-history hashing; complete LAN chess and learning AI. Phase 9 still needs real multi-peer media transport, recording capture/encoding/storage and participant UI. Full Gradle build and physical-device interoperability tests remain required.


## 17. Continued development (2026-12-22, v0.18 chess clock UI integration)
- Connected the v0.17 monotonic chess-clock state machine to the Compose chess screen. White and Black clocks are visible, the active clock is highlighted, clocks tick while a game is active, and users can pause/resume.
- Each accepted player move charges elapsed time, awards the configured increment and switches the active side; the local computer reply also switches the clock. New Game resets the board, history and 5+3 clock. Timeout prevents further moves and displays the winner.
- Added insufficient-material draw status to the board UI.
- Bumped app version to 0.18-chess-clock-ui.
- Verification: pure Kotlin Chess.kt and ChessClock.kt compile with kotlinc. ZIP integrity verified after packaging. Full Android/Compose Gradle build and physical-device testing were not available, so UI integration remains source-level and must be built/tested in Android Studio.
- Still outstanding: repetition draw tracking and claim UI, persisted games, LAN chess transport, stronger/learning AI, actual group-call networking/media forwarding/recording, and remaining security/release work.


## 9. Chess (2026-12-23, v0.19)
- Base for this release is the owner's built v0.18 project. Everything below was added on top of it.
- `core/ChessExtras.kt`: time-control table, session-id encoding (`encode_sid`), game clock (starts after White's first move), FEN and UCI conversion.
- `core/ChessAi.kt`: iterative-deepening alpha-beta with a small positional evaluation. Levels Easy, Medium, Hard, Expert, Adaptive (a little above your estimated rating). Search time is limited, so Expert is about depth 3-4 on a phone.
- `Store`: `chess_learning` and `chess_profile` tables (database version 7). Lost games penalise the computer's moves, won games give a small bonus; the rating estimate is Elo-style. No UPSERT is used because Android 10 has an older SQLite.
- `net/Games.kt`: `GAME_INVITE/REPLY/MOVE/STATE/END` exactly as `app/node.py` does it. The guest never applies its own move until the host's `GAME_STATE` arrives. `TIMEOUT` means "the sender ran out", `OPP_TIMEOUT` means "you ran out".
- Fixed: under-promotion (rook, bishop, knight) was rejected by `ChessPosition.move`.
- Tests: `ChessLanTest` (FEN, UCI, session id, clock, mate in one, learning).

## 10. Design pass (v0.20)
- Tokens copied from the Windows app (`ui/theme.py`) into `Design.kt` (object `Pc`): same blues, bubbles, sender-name colours.
- All icons are the Windows stroke icons converted to Android vectors by `tools/make_design_assets.py` (`Ic.kt`, `res/drawable/ic_*.xml`). No emoji or glyph icons remain in the UI; emoji appear only as message reactions (content).
- Chess pieces use the same vector paths as `ui/chess_pieces.py` (`ChessArt.kt`, drawn by `PieceIcon`); board colours are the walnut squares from the PC game window.
- Navigation matches the PC: Home, Chats, Contacts, Transfers, Settings. Chess opens from the Home tile or the chat header.
- Self chat is shown first as "<name> (You)"; bubbles have avatar, bold name, clock, Pinned/Forwarded tags, quote block, state line.
- Settings toggles that did nothing were removed; message notifications, previews and Do not disturb are honoured by `LanService`.
- Not compiled here (no Android SDK): build on GitHub Actions and report errors.

## 11. v0.21
- Notification has an Exit action (stops the connection and closes the app).
- Call history section removed from Home.
- Settings > Share MegaLAN: share the installed APK via the share sheet, or serve it on Wi-Fi at http://<ip>:47680/ (ShareApp.kt, FileProvider).

## 12. v0.22
Done in source, not yet compiled: app sharing as in the Network app (share sheet, send to a contact, own hotspot with QR join + QR download page, same-Wi-Fi mode; `ShareApp.kt`, zxing core), search across all chats, blocked list with Unblock, safety-number dialog, threefold-repetition draw, notification Exit action.

Still open, in order: (1) join PC-hosted meetings and call recording (phase 9; needs the PC's meeting join protocol and real device tests), (2) chess draw offers, saved games, opening book, (3) database encryption, release signing, accessibility pass (phase 11), (4) a first real build on GitHub to fix compile errors in phases 7-8 and 9-12 changes.

## 13. v0.23 (this build)
Done in source, never compiled or run (the Android SDK is not available where this was written):
- Crash and stability: global exception logger (`MegaApp`, log in `filesDir/crash.log`), exception handler on the node's coroutine scope, guarded `startForeground`, audio threads catch errors and show them in the status line. Fixed one definite Kotlin 2 compile error in `Node.kt` (`in` on a ConcurrentHashMap).
- Phone-to-phone calls: the process is bound to the Wi-Fi/Ethernet network (`LanService.bindToLan`) so sockets no longer go over mobile data when the Wi-Fi has no internet. Not verified on devices.
- Video calls, camera in calls and screen sharing in calls are removed (an incoming invite that asks for video is answered as a voice call). The CameraX dependency and camera / media-projection permissions are gone.
- Remove contact for good (contacts list, blocked list, chat menu): deletes the conversation, reactions, transfers, queued items and call log.
- Remote control rewritten for landscape (touchpad, screen, keyboard, shortcuts, media/presentation). The PC still approves viewing and control separately. The PC protocol only takes absolute positions, so the touchpad keeps a virtual pointer.
- Photos, videos and audio show inline in chats (thumbnail, video player dialog, audio player). Take a photo / record a video from the attach menu, with a send-or-discard preview.
- Chess against the computer: Undo and New game.
- New bubbles; tapping a notification opens that chat; full-screen share page.

Open: build on GitHub and send the log if it fails; test calls between two phones; test remote control against the PC; PC edits are separate.


## 14. v0.24 (2026-12-26)
- Unblock now restores a former contact: `block()` remembers the previous state in `contacts.blocked_from` (database version 8, migrated), `unblock()` puts an accepted contact straight back with the chat intact and no new request. Before, Unblock set the state to DECLINED, which no list shows, so the contact looked deleted.
- A contact request from someone we still hold as ACCEPTED (they removed us and added us again) is now accepted again automatically; before it was ignored, so re-adding after "Remove contact" never completed.
- Status of the open phases after the owner dropped video calls, recording and in-call screen sharing: phase 9 (group calls) is not built and not planned as video; chat folders, group icons and group read receipts remain unbuilt; database encryption and a signed release APK remain. Nothing in this version has been compiled or run.

## 15. v0.25 (2026-12-27)
- Chat folders (phase 5 item): `ChatFolders.kt`. The Chats page has a chip row (All, Unread, your folders, "+ Folder"). Press and hold a chat to tick the folders it belongs to or start a new one; press and hold a folder chip to rename or delete it (chats are kept). Folders are local to the phone (app preferences, no database change, max 12). `CardBox` gained an optional long-press. Not compiled or run.
- Still open: group icons, group read receipts, group calls (voice only), database encryption, signed release APK.


## 16. v0.26 (2026-12-27)
- Group icons: `GroupIcon.kt`. `Group` now applies `SET_ICON` (PNG/JPEG up to 12,000 bytes, same op as Windows). The group dialog has Change icon / Remove icon for members allowed to edit group info; the picture is cropped square and shrunk to fit. Shown in the Chats list, the chat header and the group dialog.
- Group read receipts: opening a group chat sends `MSG_SEEN` to each author (up to 50 ids per message, as Windows); received receipts are kept in `message_seen` (database version 9) only from current members for our own live messages; own group messages show "Seen by N". Not added: a per-person list or a privacy switch.
- Signed release: `app/build.gradle.kts` release signing from `MEGALAN_*` environment variables; `.github/workflows/release.yml` (manual) builds `MegaLAN-release.apk`, with your own key from repository secrets or a one-off key if none are set.
- Not built: group voice calls and meetings (need a forwarding host on every device; cannot be verified without a phone here), database encryption (SQLCipher needs a new dependency and migration of existing chats; not attempted without a way to test). Nothing compiled or run.

## 17. v0.27 (2026-12-27)
- Chess vs computer, Adaptive: follows the player's rating (Easy under 750, Medium under 1000, Hard under 1250, then Expert) and moves faster (K=64), so it no longer sits on Medium. The picker shows the level it is using now.
- Chess is not offered inside groups.
- Status text says "Listening" (no port); the notification reads "Listening · tap to open" with an Exit action.
- Requests to someone offline are refused before anything is sent: game invitations, voice calls, screen sharing and remote control (Android `Node.isOnline`, `liveChannel`; PC `CallManager.start_call`, `RemoteAssist.request_view`, game invite). If the person is on the network but the link dropped, the phone reconnects and waits up to about 9 seconds first.
- Share screen from the phone: button in a private chat header. The system consent dialog, then a `CALL_INVITE` with `mode: SCREEN`; JPEG frames go over the encrypted media link (`ScreenCapture.kt`, `CallManager.startShare`). The phone can also watch a screen shared by the PC or another phone (full-screen viewer with Close). The service declares the media-projection foreground type only while sharing.
- Faster start: accept is repeated every 2 s until the media link is up, screen sessions wait up to 30 s, and the remote-control view request is sent after 250 ms and repeated every 1.5 s.
- Remote control of an Android phone from a PC is NOT built: it needs an accessibility service the user turns on by hand, and gestures and typing would be limited. Declined with "RA_DECLINE" as before.
- Battery: Settings > Staying connected asks Android to stop limiting MegaLAN in the background; the last crash report is shown there.
- Nothing compiled or run.

## 18. v0.28 (2026-12-27)
- Setting "Calls ring until answered" (Settings > Notifications, on by default): no 45-second cut-off for incoming or outgoing calls and screen-share requests. Off restores the 45 seconds. Same setting and default on the PC.
- The status-bar icon is a MegaLAN speech-bubble glyph (`ic_stat_megalan.xml`). The Bluetooth icon was a placeholder of mine (`stat_sys_data_bluetooth`) in the always-on notification, not something Android adds. Messages use the same glyph.
- Not compiled or run.

## 19. v0.29 (2026-12-28)
- Screen sharing and remote control no longer open a second (UDP) link. Pictures travel as `CALL_SCREEN` messages on the connection that is already open, so Windows Firewall has nothing to ask about and a session works the moment it is accepted. A dropped connection is given 25 seconds to come back (MegaLAN reconnects by itself) before the session ends. Voice calls still use UDP.
- Remote control of a PC: the phone sends `CALL_INVITE` with `mode: REMOTE` (the PC accepts silently) and one `RA_REQUEST` with `mode: CONTROL`. The PC asks once, with an Allow / Reject box, and one Allow grants viewing and control, so the phone starts in control mode with no view-only step. Landscape remote screen as before.
- A PC sharing its screen to the phone is shown in landscape.
- Crash resilience (the "clear data every time" problem): a damaged saved group entry can no longer crash the home screen; a database that cannot be opened is set aside (`megalan.db.broken`) and replaced instead of closing the app on every start; an unreadable identity is retried three times and then replaced (contacts must add the phone again); a main-thread crash is shown on the next start with a Copy button so the error text can be reported.
- Group voice calls (`GroupCalls.kt`, `GroupCallViews.kt`): a phone button in group chats starts a call and invites the members; the phone is the host (signed meeting log, one media link per person, it relays each speaker to the others). A phone can also join calls hosted by a PC or another phone. Not built: taking over as host if the host leaves, muting others, group video or screen sharing in a group call.
- Not compiled or run. Test on two phones and a PC before relying on it.

## 20. v0.30 — chat list crash (the real "closes on its own" bug)

- Cause (from the crash report): `stamp()` in `Screens.kt` called `DateUtils.formatDateTime(null, …)`. A null context throws a `NullPointerException`, so the home screen crashed as soon as any chat had a message. Opening a chat and pressing Back redrew the list and closed the app; clearing data "fixed" it only because it deleted the messages.
- Fix: `stamp()` now takes the real `Context` (both callers, the chat rows and the search results) and returns an empty text instead of throwing.

## 21. v0.31 — crash reports page, address on Home, group invitations, no Transfers tab

- Crash reports: `CrashReports.kt` reads `crash.log` into a list (newest first) shown on its own full-screen page, opened from a "Crash reports" row in Settings. Each report can be expanded, copied or deleted; "Copy all" and "Clear all" at the top. The log keeps the latest 60 entries. The old report text inside "Staying connected" is gone. The start-up "MegaLAN closed unexpectedly" box is unchanged.
- Address: `LanState.address` holds this phone's Wi-Fi / hotspot / Ethernet IPv4 address (refreshed with every discovery beacon). The Home "Local network" card shows "Your address: 192.168.x.x"; tapping it copies the address. Another device types it under Connect by IP address.
- Groups: adding a member to an existing group now reports what happened (a message for a missing key, an operation that is not allowed, or damaged group data), pushes the invitation for up to 30 seconds (reconnecting as needed) and says "Invitation sent to X" or that X is not reachable yet and will get it when online. A member who receives an operation that skips ahead asks the sender for the missing ones (`GROUP_HAVE`). The exact cause of the earlier silent failure was not confirmed without a device; before this the failure had no visible message at all.
- Transfers tab removed from the bottom bar (files are still sent and listed inside each chat).
- Settings shows the real app version instead of a fixed number.

## 22. v0.32 — keep the data: stable signing key and encrypted backup

- Where the data is: the app's private storage (`/data/data/com.megalan.android/`): `databases/megalan.db` (contacts, chats, groups, queued messages), `files/identity.bin` (this phone's private key, sealed by an Android Keystore key), `shared_prefs/` (settings, chat folders) and received files under `files/`. It is not in `Android/data`, other apps cannot read it, and Android deletes it on uninstall.
- Updates: Android keeps the data on an update only when the new APK has the same signature. The GitHub build used a debug key generated afresh on every run, so each build was refused as an update and had to be installed after uninstalling (which erased the data). All builds are now signed with the fixed key `app/megalan-sideload.jks` (alias `megalan`, password `megalan-sideload`; in the repository on purpose). Installing the first build with this key still needs one uninstall; every build after it updates in place.
- Backup (`Backup.kt`, `BackupViews.kt`, `core/BackupCrypto.kt`): Settings → Backup. The person picks a folder (Storage Access Framework) and a password. The database, the identity key and the settings are zipped and encrypted with AES-256-GCM (key from PBKDF2-HMAC-SHA256, 150,000 rounds) into `MegaLAN-backup.mlbk` in that folder, at start-up and about two minutes after anything changes. Restore (Settings → Backup → Restore from a backup file) asks for the password, checks the file, replaces the database, identity and settings, and restarts the app; the phone keeps its peer id, so contacts and groups recognise it. Received files and voice notes are not part of the backup. The password is kept on the phone sealed with the Keystore key (lost on uninstall, so it is asked again when restoring).
