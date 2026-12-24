# What is verified and what is not

State of 2026-12-24. "Emulator" means Android 17 (API 37), arm64, 16 KB memory pages, unless another version is named.
**Nothing has run on a real phone yet**, and no real Slack notification was ever read.

## How to repeat it

```sh
./gradlew :core:test                                                   # 169 tests, no device
./gradlew :app:lintDebug :app:lintRelease :publisher:lintDebug
./gradlew :app:assembleDebug :app:assembleRelease :app:assembleDebugAndroidTest :publisher:assembleDebug
scripts/check_apk.py app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

Device tests change system settings and set a PIN, so they refuse to run on anything but an emulator:

```sh
adb install -r publisher/build/outputs/apk/debug/publisher-debug.apk
./gradlew :app:connectedDebugAndroidTest       # Gradle uninstalls the app afterwards
scripts/restart_test.sh emulator-5554          # needs the app, test and publisher APKs installed
```

The test with real weights is skipped unless you ask for it. Copy the model to Downloads on the emulator first:

```sh
adb shell am instrument -w -e realModel gemma-4-E2B-it.litertlm \
  -e class io.github.arcbjorn.chuikanri.SetupTest#realModelReadsAMessageOffline \
  io.github.arcbjorn.chuikanri.debug.test/androidx.test.runner.AndroidJUnitRunner
```

## Verified

| What | How |
|---|---|
| Parsing, reconciliation, scope, ranking, incidents, deadlines, daylight saving, validation of model output | `:core:test` |
| A second app's notifications arrive through the real listener, are stored encrypted and ranked | `LiveTest` |
| `[A,B]`, `[A,B,C]`, repost gives three messages. Two identical messages stay two. | `LiveTest`, `:core:test` |
| Hidden preview, other workspace, other app: nothing stored | `LiveTest` |
| INC-17 repeated gives one alert. INC-18 does not resolve it, INC-17 does. After that the same incident pages again. | `LiveTest`, `:core:test` |
| A message with typical orders to a model gains nothing, whatever the model says about it | `LiveTest`, `AnalystTest`, `:core:test`, and with both real models on a Mac |
| Pause, revoked access, dismissed notification | `LiveTest` |
| A message that reaches the phone long after it was sent still counts as new | `RecordsTest`, `:core:test` |
| A notification removed by its own app is a hint and closes nothing. One swiped away by the user is no hint. | `LiveTest`, `RecordsTest` |
| A brief alerts only when it holds something new, not while the app is open, and its notification goes away when the app is read | `LiveTest`, `RecordsTest` |
| Data of the first database version survives both updates to the current one | `StoreTest`, with an encrypted database |
| Questions with people, channels, days and deadlines | 34 examples in `:core:test`, `AskTest` in the demo |
| Switching between screens shows no empty page | Screen recordings on the emulator, measured frame by frame in the demo |
| Erase, pause, scope change or expiry while the model is working: the late result is dropped | `AnalystTest` |
| Erase while notifications arrive and Android connects the listener again: nothing comes back | `LiveTest` |
| No readable content in the app's files, checked with a marker word in UTF-8 and UTF-16 | `LiveTest` |
| Lock with PIN, cancel, removed screen lock | `LockTest` |
| Erasing while screens are reading does not crash. It did, until a run on a busy computer showed it. | `StoreTest`, which fails without the fix |
| Slack installed after the setup is read without a restart | `LiveTest` |
| Time without capture does not count as covered: no Slack, nothing in scope, a pause, a lost listener, the app not running | `LiveTest`, `scripts/restart_test.sh`, which fails without the fix |
| A full phone is reported, and what is still in the notification list is stored once there is room | `LiveTest`, with a size limit on the database |
| A pause or a narrower scope that no longer fits on a full phone applies all the same, says that it is not saved, and is saved later. If the process ends before that and the change was about what is captured, capture stays off, and the app says why. Erasing needs no free space. An incident still alerts, once. | `StoreTest`, `LiveTest`, with the same limit |
| A database that does not open for the moment is not called damaged | `StoreTest` |
| Messages that arrive in the wrong order never hide each other, and the user's decisions stay with their items | `RecordsTest` and 2,000 random cases in `:core:test`. Before, a late message could make a request disappear. |
| A wrong clock deletes nothing, blocks neither briefs nor capture for long, and never widens consent | `LiveTest` sets the clock of the emulator two days ahead and two days back, `RecordsTest`, `TrueClockTest`, `ReconcilerTest` |
| A page alerts even when the process ended between storing, ranking and announcing it, and never twice | `LiveTest` |
| While the app is open, an expired message does not hide the newer ones of the same request, and nothing runs while there is nothing to do | `LiveTest` |
| Removing or replacing a model also deletes what the runtime has prepared for it | `ImporterTest` |
| Turning on the screen or opening the app does not cancel an analysis that a job has started | `LiveTest`, which fails without the fix |
| Removing the model takes back everything it said, in one step | `AnalystTest` |
| Android's memory limit ends only the process of the model, and the app recognizes the reason | `ModelProcessTest` on Android 17 QPR2, where the emulator has the limit turned on |
| Gemma 4 E2B on the CPU stays far below that limit: at most about 0.5 GB counted of 4 GB allowed in the background | `SetupTest` with the real model on an emulator with 6 GB, sampled once per second |
| A workspace that Slack spells differently is shown and can be taken over without losing stored messages | `LiveTest` |
| Text that Android or Slack hides is recognized in the language of the phone | `SnapshotReaderTest` |
| The brief is made on time while the model is still working, and never a second time | `LiveTest`, `RecordsTest` |
| A message that was stored when the process ended is ranked at the next start, and an incident still alerts. Before, it stayed out of every list. | `RecordsTest`, `LiveTest` |
| A brief that Android held back is made when the screen turns on | `LiveTest`, with a clock that is moved forward |
| The model runs in its own process, without access to the database. A native crash, a call that never returns and a driver that garbles text end or replace only the model, and the other messages are read in the same run. | `ModelProcessTest`, with real crashes of a real process and a stand-in for the model |
| Three busy days: with 6,000 messages stored, one more is ranked in under a second and search reaches the oldest | `LoadTest`. Before, 3,000 messages meant 4 seconds for each new one. |
| Messages the model could not read are counted. One conversation that makes it fail does not block the others. | `AnalystTest` |
| A failed or cancelled model import leaves no file behind | `ImporterTest` |
| An open answer loses what expired or left the scope, and is forgotten after leaving the app | `LiveTest` |
| The widget announces only a brief that waits. Decisions, lost access, expiry and erasing show there at once. | `LiveTest` |
| The state Android saves for a screen is empty | `LiveTest` |
| Counts of the fields Slack fills in contain no content and leave out rejected messages | `RecordsTest`, `:core:test` |
| Requests, questions, notes and noise are told apart in 500 invented messages, with the same result on Android's regular expression engine | `MessageSetTest`, on the computer and on the emulator, see [BENCHMARK.md](BENCHMARK.md) |
| One thought in several messages, reminders, and requests that are settled later are understood in 360 invented conversations | `ConversationSetTest`, on the computer and on the emulator, see [BENCHMARK.md](BENCHMARK.md) |
| A request that brings its subject from another message loses it when that message expires. A choice about a remark does not pass to the request after it. What seems settled comes last and stays open. | `RecordsTest` |
| Explanations, thanks for a promise, answers to others and a bot's reports do not make an open request look settled, and what else a message says keeps its own place | `FollowUpTest`, with the cases of three independent reviews that broke earlier versions. In a one-off run of 75,000 random conversations with decisions in between, no open request sank. |
| What was written after a request is shown with it in the captured words, without moving, closing or reopening it. The user's own words are marked as such, and an edited message counts in its last version. | `LaterTest`, `RecordsTest`, `AskTest`. In a one-off run of 20,000 random conversations, everything else stayed exactly as it was without this line. |
| After an update of the app or a change of the time zone, what is already stored is ranked again without waiting for a message. The user's decisions stay. | `RecordsTest`, and once by hand on the emulator: the new version was installed over an older one, and a stored request showed what only the new rules find |
| Every captured message is behind some item, whatever the order of arrival, also when messages are joined | `ConversationTest` |
| A 4,000-character message built to slow the rules down is read in under a second and does not exhaust a small stack | `MessageSetTest`. `:core:test` runs with a 320 KB stack, because this failed on GitHub's Linux and not on a Mac. |
| A broken model answer is stopped early and does not cost the other messages their reading | `:core:test`, `AnalystTest`, and with Gemma 4 E2B on a Mac: 35 s became 3 to 4 s |
| Setup from the first screen to a ranked message, in airplane mode | `SetupTest` |
| Restart with a PIN: nothing runs before the first unlock, then capture continues without opening the app. The same after the process was killed. | `scripts/restart_test.sh` |
| A new time zone moves the next brief | `LiveTest` |
| A slow background run neither undoes the capture switch nor plans jobs after erasing | `LiveTest`, which fails without the fix |
| Android refuses every network socket to the app's process | `OfflineTest` |
| Gemma 4 E2B imported through the system file picker in airplane mode, hash checked, one message read on the CPU, nothing of it in the log | `SetupTest`, emulator only |
| If the GPU fails, the CPU is used | Happened for real in that run, and `AnalystTest` |
| Accessibility services without a disability purpose cannot read messages, from Android 14 on | `LockTest`, with a spy that reads another app at the same time. On Android 13 the same spy can read them. |
| Everything that can be tapped has a name for screen readers and is at least 48 dp large, on all demo and settings screens | `AccessibilityTest`. Whether TalkBack reads it in a sensible order needs a person. |
| Android 13 to 17 | The whole device suite on emulators with API 33, 34, 35 and 36 (4 KB pages), 37.0 and 37.2 (16 KB pages). The restart on 13 and 17. Skipped on 13: the spy and starting the listener over. Skipped on 13 and 14: text hidden by Android. Skipped before 37.2: the memory limit. These need a newer Android. |
| Crash reports carry no text | `CrashTextTest` |
| The release build starts, runs the demo and does not open its files to a computer | By hand on the emulator, signed with a throwaway key |
| Permissions, exported components, native libraries, 16 KB alignment in the packaged APKs | `scripts/check_apk.py` |
| Screens in light, dark and with text at 200 percent | Looked at by hand on the emulator: demo screens, setup and all settings pages |
| The checks above that need no device | GitHub runs `:core:test`, lint, the builds and `check_apk.py` on every push |

## Not verified

| What | Why | Next step |
|---|---|---|
| Anything on a real phone | No phone was connected | [FIELD_TEST.md](FIELD_TEST.md) |
| That Slack removes notifications of messages read elsewhere | Slack's engineers [described it in 2021](https://slack.engineering/building-android-conversation-bubbles/). Not seen on a phone. | Field test, step 5 |
| The fields Slack really fills in | Needs a signed-in Slack app. The parser follows Android's documentation. | Field test, step 5 |
| Slack's certificate on a phone | The four digests come from Slack's own site. They were not compared with an installed app. | Setup shows an error if they do not match |
| Model on the phone's GPU, speed, memory, heat, battery | Needs the phone | [BENCHMARK.md](BENCHMARK.md) |
| Android's memory limit while the model uses the GPU | The emulator has no usable GPU. How much of a driver's memory counts is not documented. | Field test, step 4 |
| Gemma 4 E4B in the app | It was only loaded on a Mac, by the same engine code | Import it |
| Fingerprint and face | Only the PIN path was driven by a test | Field test, step 3 |
| A listener that Android has given up on | It could not be provoked on the emulator. The app asks for a new connection after 30 seconds, and only that request was tested. | Watch the health check |
| Long-term reliability of background jobs | Doze was not simulated for hours | A day of use with the health check |

## Limits of these checks

- The marker search covers the app's own directories. It cannot see what Android itself stores, such as its notification history.
- The APK check reads the manifest, class names and library headers. It is not an audit of the native code.
- The rules and the model were measured on short invented messages in English, written by one AI agent.
- Tests of races repeat the critical moment on purpose. They cannot prove that no other order of events exists.
