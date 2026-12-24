# What is verified and what is not

State of 2026-12-24. "Emulator" means Android API 37, arm64, 16 KB memory pages. **Nothing has run on a real phone yet**,
and no real Slack notification was ever read.

## How to repeat it

```sh
./gradlew :core:test                                                   # 74 tests, no device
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
| A message that gives orders gains nothing | `LiveTest`, `AnalystTest` |
| Pause, revoked access, dismissed notification | `LiveTest` |
| Erase, pause, scope change or expiry while the model is working: the late result is dropped | `AnalystTest` |
| No readable content in the app's files, checked with a marker word in UTF-8 and UTF-16 | `LiveTest` |
| Lock with PIN, cancel, removed screen lock | `LockTest` |
| Setup from the first screen to a ranked message, in airplane mode | `SetupTest` |
| Restart with a PIN: nothing runs before the first unlock, then capture continues without opening the app | `scripts/restart_test.sh` |
| A new time zone moves the next brief | `LiveTest` |
| Android refuses every network socket to the app's process | `OfflineTest` |
| Gemma 4 E2B imported through the system file picker in airplane mode, hash checked, one message read on the CPU | `SetupTest`, emulator only |
| If the GPU fails, the CPU is used | Happened for real in that run, and `AnalystTest` |
| Accessibility services without a disability purpose cannot read messages | `LockTest`, with a spy that reads another app at the same time |
| Crash reports carry no text | `CrashTextTest` |
| The release build starts, runs the demo and does not open its files to a computer | By hand on the emulator, signed with a throwaway key |
| Permissions, exported components, native libraries, 16 KB alignment in the packaged APKs | `scripts/check_apk.py` |
| Screens in light, dark and with text at 200 percent | Looked at by hand on the emulator: demo screens and setup. The settings pages only in the default look. |

## Not verified

| What | Why | Next step |
|---|---|---|
| Anything on a real phone | No phone was connected | [FIELD_TEST.md](FIELD_TEST.md) |
| The fields Slack really fills in | Needs a signed-in Slack app. The parser follows Android's documentation. | Field test, step 5 |
| Slack's certificate on a phone | The four digests come from Slack's own site. They were not compared with an installed app. | Setup shows an error if they do not match |
| Model on the phone's GPU, speed, memory, heat, battery | Needs the phone | [BENCHMARK.md](BENCHMARK.md) |
| Gemma 4 E4B | Same code path, never loaded | Import it |
| Fingerprint and face | Only the PIN path was driven by a test | Field test, step 3 |
| Android 13 to 16 | Only API 37 was used | Run the device tests there |
| Long-term reliability of background jobs | Doze was not simulated for hours | A day of use with the health check |

## Limits of these checks

- The marker search covers the app's own directories. It cannot see what Android itself stores, such as its notification history.
- The APK check reads the manifest, class names and library headers. It is not an audit of the native code.
- The model evaluation uses 32 short invented messages. The database has one version so far, so there is no migration to test.
- Tests of races repeat the critical moment on purpose. They cannot prove that no other order of events exists.
