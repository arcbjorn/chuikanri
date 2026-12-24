# What is verified and what is not

State of 2026-12-24. "Emulator" means Android 17 (API 37), arm64, 16 KB memory pages, unless Android 13 is named.
**Nothing has run on a real phone yet**, and no real Slack notification was ever read.

## How to repeat it

```sh
./gradlew :core:test                                                   # 90 tests, no device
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
| INC-17 repeated gives one alert. INC-18 does not resolve it, INC-17 does. | `LiveTest` |
| A message with typical orders to a model gains nothing, whatever the model says about it | `LiveTest`, `AnalystTest`, `:core:test`, and with both real models on a Mac |
| Pause, revoked access, dismissed notification | `LiveTest` |
| A message that reaches the phone long after it was sent still counts as new | `RecordsTest`, `:core:test` |
| A notification removed by its own app is a hint and closes nothing. One swiped away by the user is no hint. | `LiveTest`, `RecordsTest` |
| A brief alerts only when it holds something new, not while the app is open, and its notification goes away when the app is read | `LiveTest`, `RecordsTest` |
| Data of the first database version survives the update to the second | `StoreTest`, with an encrypted database |
| Questions with people, channels, days and deadlines | 34 examples in `:core:test`, `AskTest` in the demo |
| Switching between screens shows no empty page | Screen recordings on the emulator, measured frame by frame in the demo |
| Erase, pause, scope change or expiry while the model is working: the late result is dropped | `AnalystTest` |
| No readable content in the app's files, checked with a marker word in UTF-8 and UTF-16 | `LiveTest` |
| Lock with PIN, cancel, removed screen lock | `LockTest` |
| Erasing while screens are reading does not crash. It did, until a run on a busy computer showed it. | `StoreTest`, which fails without the fix |
| Slack installed after the setup is read without a restart | `LiveTest` |
| Counts of the fields Slack fills in contain no content and leave out rejected messages | `RecordsTest`, `:core:test` |
| Requests, questions, notes and noise are told apart in 500 invented messages, with the same result on Android's regular expression engine | `MessageSetTest`, on the computer and on the emulator, see [BENCHMARK.md](BENCHMARK.md) |
| A 4,000-character message built to slow the rules down is read in under a second and does not exhaust a small stack | `MessageSetTest`. `:core:test` runs with a 320 KB stack, because this failed on GitHub's Linux and not on a Mac. |
| A broken model answer is stopped early and does not cost the other messages their reading | `:core:test`, `AnalystTest`, and with Gemma 4 E2B on a Mac: 35 s became 3 to 4 s |
| Setup from the first screen to a ranked message, in airplane mode | `SetupTest` |
| Restart with a PIN: nothing runs before the first unlock, then capture continues without opening the app | `scripts/restart_test.sh` |
| A new time zone moves the next brief | `LiveTest` |
| A slow background run neither undoes the capture switch nor plans jobs after erasing | `LiveTest`, which fails without the fix |
| Android refuses every network socket to the app's process | `OfflineTest` |
| Gemma 4 E2B imported through the system file picker in airplane mode, hash checked, one message read on the CPU | `SetupTest`, emulator only |
| If the GPU fails, the CPU is used | Happened for real in that run, and `AnalystTest` |
| Accessibility services without a disability purpose cannot read messages, from Android 14 on | `LockTest`, with a spy that reads another app at the same time. On Android 13 the same spy can read them. |
| Android 13, the oldest supported version | The whole device suite and the restart on an API 33 emulator with 4 KB pages, without the accessibility test above and the real model. Not repeated since database version 2, late arrivals and the new questions were added. |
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
| Gemma 4 E4B in the app | It was only loaded on a Mac, by the same engine code | Import it |
| Fingerprint and face | Only the PIN path was driven by a test | Field test, step 3 |
| Android 14 to 16 | Only 13 and 17 were used | Run the device tests there |
| Long-term reliability of background jobs | Doze was not simulated for hours | A day of use with the health check |

## Limits of these checks

- The marker search covers the app's own directories. It cannot see what Android itself stores, such as its notification history.
- The APK check reads the manifest, class names and library headers. It is not an audit of the native code.
- The rules and the model were measured on short invented messages in English, written by one AI agent.
- Tests of races repeat the critical moment on purpose. They cannot prove that no other order of events exists.
