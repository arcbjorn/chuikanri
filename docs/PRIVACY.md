# Privacy and threat model

## What is protected

Slack notification text, sender and channel names, your own names and rules, and everything derived from them.

## Where data is, and who can read it

| Place | Content | Protection |
|---|---|---|
| `databases/brief.db` and its journal | Messages, items, settings, model wording | SQLCipher with a random 256-bit key. The journal is encrypted too. |
| `no_backup/database.key` | That key, wrapped | AES-GCM with a key inside Android Keystore, in StrongBox where the phone has it |
| `no_backup/models`, `no_backup/model-cache` | The imported model and compiled GPU programs | App-private. No messages. |
| Memory | The lists behind the screens and an open answer until a few seconds after you leave the app, sentences the rules have read until their message is deleted, the current prompt, tap actions of notifications that are on screen now | Gone when the process ends |
| Glance and WorkManager files | Widget layout, job times | No message content. Counts only if you turn them on. |
| Alerts | Fixed sentences | Counts only if you turn them on |

Nothing is in Android backups or device transfers. There is no export, no share button and no log output with content.
Captured text cannot be selected or copied.

## What other software on the phone can see

| Who | What stops it | What is left |
|---|---|---|
| Accessibility services | From Android 14 on, only services that declare themselves a tool for people with disabilities can read the screen of this app. `LockTest` tries it with a service that does not. | A service that makes this claim falsely. Android 13. |
| Screenshots, screen sharing, recents, assistants | Secure window, no recents picture | A camera. The demo can be captured on purpose. |
| Autofill and Android's content capture | Turned off for the whole window | Nothing known |
| Keyboards | Asked not to learn | A keyboard may ignore that |
| Lock screen | Alerts have fixed text. The widget asks not to be shown there. | Launchers and older versions that ignore the wish. Without counts it only says "Brief ready". |
| Crash reports | Only the type of an error and its place in the code are handed over, never its text | Android writes the full error of a crash to the system log first, which bug reports contain. A crash in native code can include pieces of memory. The model runs in a separate process, which holds the current prompt, never the database or its key. |
| A computer with USB debugging | A release build does not open its files to it | It can list the notifications that are on the phone at that moment, from every app. **A debug build gives it everything**, so use one only with invented messages. |

## No network

The app does not request `INTERNET` or any other network permission. Android enforces this for Kotlin code and for
native libraries, in both processes of the app, because the permission belongs to the app and not to a process: `OfflineTest` runs inside the app's process and gets `EPERM` for every IPv4 and IPv6 socket.
`scripts/check_apk.py` checks the packaged APK, including what dependencies add.

LiteRT-LM contains an optional updater (`ModelSync`) that can fetch model files over HTTP. The app never calls it, the
check fails if any class starts to, and without the permission it could not connect. AndroidX also contains unused network helper classes.

The app does ask Android what time it is according to the network, because a wrong clock would delete messages too
early or too late. Android finds that out by itself, and the app sends nothing for it.
Right after a restart Android has not asked the network yet. If the clock of the phone is wrong as well, messages can expire
early in that moment, and capture that is turned on then can begin too early or too late.

An app without a network permission can still hand data to another app that has one. This app does that nowhere: it
starts only Slack and Android settings, and passes no text to them.

## Decisions with a cost

**Notification access covers every app.** Android has no Slack-only option. The first line of the callback compares
the package name and drops everything else before any field is read. That is a promise of this code, not of Android.

**The key works while the phone is locked.** Otherwise nothing could be stored until you unlock. After a restart the
files stay unreadable until the first unlock, because they are in credential-encrypted storage. The fingerprint prompt
therefore protects the screen, not the key. Somebody who can run code as this app on an unlocked-once phone can read the database.

**The sender is verified by certificate.** Slack publishes four signing certificates at
`slack.com/.well-known/assetlinks.json`. They are compiled in. If Slack moves to a new key, capture stops with a visible message until the list is updated.

**Other profiles are left alone.** If Slack runs in a work profile, an app outside could receive its notifications
unless the employer blocks that. This app drops them, because the separation is there for a reason.

**It counts which fields Slack fills in.** The health check shows, for example, that 9 of 12 notifications named the
workspace. Only the presence of a field is counted, for notifications in your scope or without a workspace name. The
counts are stored encrypted and expire with everything else.

**"Compare with Slack" shows more than your scope.** It reads the Slack notifications that are on the phone at that
moment, also those outside your scope, because its purpose is to show why something is left out. It runs only when you
tap it and not during a pause, keeps the result in memory while the page is open, and stores nothing.

**The workspace can be unknown.** Slack may name the workspace only when several are signed in. With a restricted
scope, a notification without a workspace name is dropped and counted, unless you state that you use only one.

**It remembers when Slack took a notification away.** Slack removes a notification once its message was read on some
device. The app stores that time next to the message and shows it as a hint. It never marks anything as done because of
it, and the time expires with the message. A notification that you swipe away yourself is not recorded.

## Attacks considered

| Attack | What stops it | What is left |
|---|---|---|
| A message gives orders to the model | Text is passed as JSON data. Output must match a schema and cite exact text from the same batch. Pages, navigation, settings and alerts are never taken from the model, and nothing it says counts for a message with typical orders to a model in it. | Orders in unusual words: a misleading summary next to the original message, or a message that is shown as a request to you and is none |
| A message fakes a page | Needs your rule: trusted sender name, rotation, active word and incident ID | Anybody who can post under your paging tool's name in that channel |
| Another app fakes Slack | Package name and certificate | None known without breaking Android's signature check |
| Someone picks up the unlocked phone | App lock on every start, hidden recents, blocked screenshots | Lock turned off, or the person knows your PIN |
| Stolen phone, powered off | File-based encryption and SQLCipher | Strength of your PIN |
| Late results after erase, pause or a scope change | A generation number and a permission check inside the same transaction that writes | None known, see `StoreTest`, `AnalystTest` and `LiveTest` |
| A manipulated model file | Published SHA-256, or one you enter from the publisher | Bugs in the native runtime when it reads a file whose hash you accepted yourself |

## Not covered

- Android can keep a notification history of its own (Settings, Notifications, Notification history).
- Other apps with notification access read the same Slack notifications on their own.
- A rooted or compromised phone.
- Flash storage can keep encrypted remains of deleted pages for a while. "Erase everything" destroys the key first, so those remains cannot be decrypted.
- "Erase everything" cannot take back notification access. Android only lets you do that in its settings.
- Slack and your employer keep their own copies and logs.

## Other people

The messages were written by colleagues who did not agree to a second copy. Android gives them no sign of it. That is a
reason to choose few channels and a short retention, and to leave "All Slack notifications" alone. There is no way to
export or share what was captured, and that is on purpose.

## This repository

It contains invented messages only. The commit address is GitHub's no-reply address and commit times are in UTC. The
APK contains no commit ID, no build paths of this project and no name in its certificate unless you put one there.

## Retention

The default is 24 hours from the time a message was sent. Every query applies the limit itself, so a late cleanup job
shows nothing old. A reposted notification does not extend it. When a message expires, its items, briefs, citations and
model wording go with it. For up to 72 more hours the app keeps salted hashes that let it recognize a repost.
The times of briefs, without their content, stay for at least 48 hours so that none is made twice. Deletion goes on when capture is paused or off.
