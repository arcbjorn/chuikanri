# Field test on a phone

Nothing in this list has been done yet. Steps 1 to 4 use invented messages only.
Do step 5 only after you have confirmed that your employer allows it.

## 1. Install

- [ ] `adb devices` shows the phone
- [ ] `adb install app/build/outputs/apk/debug/app-debug.apk`
- [ ] `adb install publisher/build/outputs/apk/debug/publisher-debug.apk`
- [ ] `adb shell getconf PAGE_SIZE`, note 4096 or 16384
- [ ] The demo opens, light and dark theme, largest font size

## 2. Synthetic messages

- [ ] Set up with the workspace name `Northwind (demo)` and "Every conversation in it"
- [ ] Allow notification access. If Android blocks it, see restricted settings in [TROUBLESHOOTING.md](TROUBLESHOOTING.md).
- [ ] Settings, Capture and coverage, turn on "Also read the synthetic publisher"
- [ ] Open Synthetic publisher, allow notifications, tap each scenario
- [ ] "Direct request" is at the top as "Needs you". "Drill" and "Message that gives orders" cause no incident.
- [ ] "Notification that grows and repeats" adds three messages, "Two identical messages" adds two
- [ ] "Open in Slack" opens the synthetic message. After you dismiss the notification, the button says "Open Slack".
- [ ] Pause, post something, resume. The message from the pause does not appear.

## 3. Lock and widget

- [ ] Fingerprint, face and PIN each unlock. Cancel shows nothing.
- [ ] Recents shows no content
- [ ] While counts are off, the widget says "Brief ready" when an unread brief waits, and otherwise only the name of the app
- [ ] Restart the phone. Before the first unlock nothing runs. Afterwards capture continues.

## 4. Offline model

- [ ] Import E2B as described in [MODEL.md](MODEL.md)
- [ ] Turn on airplane mode, Wi-Fi and Bluetooth off
- [ ] Post "Direct request" and refresh. The item shows a model interpretation.
- [ ] Settings, Local model shows GPU or CPU. Note which, and the last error if there is one.
- [ ] `adb shell am memory-limiter status` shows the memory limits of this phone. `adb shell dumpsys activity exit-info io.github.arcbjorn.chuikanri.debug` shows whether Android ended the process of the model, and why.
- [ ] Run the benchmark, see [BENCHMARK.md](BENCHMARK.md). Repeat for E4B if there is room.
- [ ] Watch the battery page of Android for a day with the default schedule

Slack itself needs a connection to receive new messages. Airplane mode only shows that this app does not.

## 5. Slack

Use a release build signed with your own key from here on, see "Which build to install" in the [README](../README.md).

- [ ] Remove the debug app and the synthetic publisher
- [ ] Install the signed release build, set it up, import the model again
- [ ] Turn off USB debugging

In Slack on the phone, under Notifications:

- [ ] Mobile notifications: immediately, even if you are active
- [ ] Direct messages, mentions and keywords by default
- [ ] All new messages for the few channels you selected here
- [ ] Replies to threads you follow, where your workspace allows it
- [ ] Leave preview settings of your employer as they are

Then:

- [ ] Leave a channel message, a direct message and a thread reply unread. Before you start capture, open Settings, Capture and coverage and tap "Look now". Compare workspace, place and sender with Slack. This is the first real check of the parser, which was built from Android's documented fields and not from recorded Slack notifications.
- [ ] If Slack spells the workspace differently, take over its spelling there
- [ ] Choose the narrowest scope that helps, start capture
- [ ] Ask a colleague for one direct message, one mention and one thread reply. Compare with the health check.
- [ ] Read one of these messages on a computer. When Slack removes the notification, the item says "Slack removed its notification" and stays open.
- [ ] Stay active in Slack on a computer, so that Slack holds a request back. When it reaches the phone, it is listed under "Since you last looked".
- [ ] Look at "What Slack puts in its notifications" under Capture and coverage after a day and note the five shares.
- [ ] Try one channel, one private channel, one thread and one direct message. A low share for "Channel or chat recognized" says which of them Slack labels differently.
