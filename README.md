# Chūi kanri

Attention management for Slack on Android. The app reads Slack notifications on your phone, stores them encrypted,
sorts them with fixed rules and shows the original message behind every line. A local language model can add shorter
wording and answers. The app has no network permission.

It only knows what Slack put into a notification. It is not a Slack client, sends nothing and dismisses nothing.

Not affiliated with Slack.

## Try it

```sh
adb install app/build/outputs/apk/debug/app-debug.apk
```

Open the app and tap "Try it with invented messages". The demo needs no permission, no Slack and no model. Its model
output is simulated and labelled as such.

## Build

You need JDK 21, Python 3 and the Android SDK with `platforms;android-37.2` and `build-tools;37.0.0`. All library versions are
pinned in `gradle/libs.versions.toml`, Gradle itself in the wrapper.

```sh
. scripts/env.sh                      # finds Android Studio's JDK and the SDK on a Mac
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :publisher:assembleDebug    # publisher/build/outputs/apk/debug/publisher-debug.apk
./gradlew :app:assembleRelease        # unsigned, for your own key
```

The debug build can be installed as it is. It differs from the release build in one way that matters: it contains a
switch to also read the synthetic publisher. The switch is off until you turn it on.

## Check

```sh
./gradlew :core:test
./gradlew :app:lintDebug :app:lintRelease :publisher:lintDebug
scripts/check_apk.py app/build/outputs/apk/debug/app-debug.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

Device tests and what has been verified so far are described in [docs/VERIFICATION.md](docs/VERIFICATION.md).

## Parts

| Path | Content |
|---|---|
| `core` | Parsing, scope, ranking, incidents, deadlines, validation of model output, scheduling. Plain Kotlin. |
| `app` | Capture, encrypted store, model, screens, widget, alerts |
| `publisher` | A separate app that posts invented notifications. Never install it for daily use. |
| `eval` | Runs the same prompt and checks with a real model on a computer |

## Read more

- [Privacy and threat model](docs/PRIVACY.md)
- [Set up a local model](docs/MODEL.md)
- [Troubleshooting](docs/TROUBLESHOOTING.md)
- [Field test on a phone](docs/FIELD_TEST.md)
- [Benchmark](docs/BENCHMARK.md)
- [What is verified and what is not](docs/VERIFICATION.md)
