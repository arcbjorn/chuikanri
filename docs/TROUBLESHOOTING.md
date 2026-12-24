# Troubleshooting

Settings, Capture and coverage shows counts for each of these cases.

| What you see | Likely reason | What to do |
|---|---|---|
| "Notification access is not granted" | It was never given, or Android revoked it | Change or revoke access, then allow Chūi kanri |
| The switch in Android settings is greyed out | Android restricts sensitive access for apps that were not installed from a store | Open the app's info page in Android settings, tap the menu in the corner, Allow restricted settings |
| "Android has disconnected the listener" | The app was updated or stopped by the system | Open the app and wait half a minute, it then asks Android for a new connection. If it stays, turn notification access off and on. |
| "Nothing is in scope yet" | No workspace, channel or direct messages are selected | Settings, What is captured |
| "This phone ran out of space" | The latest messages could not be stored | Free some space. Capture goes on by itself, and what is still in the notification list is read again. |
| "Your last change in the settings is not saved" | The phone is full. The change applies, but it is lost when Android closes the app. If it was about what is captured, capture then stays off. | Free some space and open the app again. |
| "Your last change to what may be captured was lost" | Android closed the app before that change could be saved | Check "What is captured", then resume |
| Times in the app, briefs and quiet hours are off by whole hours | The clock of the phone was set by hand and its time zone is wrong. The app uses the time from the network. | Set the time zone in Android's settings |
| "Workspace not stated" goes up | Slack left out the workspace name, which it may do with one workspace | Under What is captured, state that Slack is signed in to this workspace only |
| "Out of scope" goes up | The workspace or channel name differs from what you entered | Under Capture and coverage tap "Look now". It shows the names as Slack writes them and offers the right spelling of the workspace. |
| "Slack app: not installed", but you use Slack on this phone | It is in a work profile or a private space | This app does not read it there. Android gives listeners inside a work profile nothing, and from the personal side this app ignores other profiles on purpose. |
| Requests are missed or land in the wrong list | Slack may fill its notifications differently from what the parser expects | Look at "What Slack puts in its notifications". Low shares there explain most mistakes, and the counts can be reported without any message. |
| "A later message suggests that this is settled", but it is not | The rules read a later message as the end of the matter | Open the menu of the item and mark it as "Needs you". Your choice stays. |
| "Sam wrote later" shows something that has nothing to do with the request | The app shows what was written last in the same place and cannot tell whether it belongs there | Nothing follows from this line. Tap the item to read the conversation. |
| "Without a preview" goes up | Slack or your employer hides message text in notifications | Nothing here can or should change that |
| Nothing arrives while you use Slack on a computer | Slack holds back mobile notifications while you are active elsewhere | In Slack, Notifications, set mobile notifications to be sent immediately, even if you are active |
| "The installed Slack app could not be verified" | It is signed with a certificate that Slack did not publish when this was built | Compare with `slack.com/.well-known/assetlinks.json` and update `Sources.kt` |
| "Your data cannot be opened" | The Keystore key is gone, for example after a restore | Try again. If it stays, the data is lost and only erasing helps. Nothing is deleted without asking. |
| Briefs come late | Android delays background jobs while the phone sleeps | The brief is made at the latest when the screen turns on or the next message arrives. Exact alarms are left out on purpose. |
| The model fails to import | The message names the reason: hash, format, space or test | See [MODEL.md](MODEL.md) |
| "Last error: crashed" or "out of memory" | The process of the model ended. Capture is not affected. | The app goes on by itself, on the CPU if it was the GPU. If it keeps happening, use E2B instead of E4B, or remove the model. |
| "The GPU did not work with this model" | Driver or memory limits | The CPU is used. Try the GPU again after a system update. |
| "The model gave no usable answer" with a number | The model failed on these messages, or they are too long for it | Nothing is lost, the rules have read them. If the number keeps growing, note the last error under Local model. |
| Answers are cut or slow | Heat, low memory | Refresh later, or use E2B instead of E4B |

## Development

| Problem | Reason |
|---|---|
| `checkDebugAarMetadata` fails | Platform 37.2 is missing. Compose needs 37.1 or newer to compile. |
| `scripts/eval.sh` ends with `UnsupportedClassVersionError` | The desktop LiteRT-LM needs Java 25 or newer. Set `EVAL_JAVA_HOME`. |
| Device tests refuse to run | They grant access and set a PIN, so they only run on an emulator |
