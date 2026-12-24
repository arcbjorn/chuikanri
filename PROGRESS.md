# Progress

Working notes for whoever picks this up next.

## Milestones

- [x] Toolchain: SDK 37.2, Gradle 9.9.4, AGP 9.5.3, Kotlin 2.4.21, versions resolved from Maven
- [x] Core logic: parsing, reconciliation, scope, ranking, incidents, deadlines, validation, scheduling
- [x] Real model evaluation on the Mac (`:eval`)
- [x] Slice 1: synthetic notification to encrypted store to ranked screen
- [x] Slice 2: live capture controls, onboarding, app lock
- [x] Slice 3: model import, inference, evidence validation
- [x] Slice 4: briefings, Ask, widget, alerts, scheduling
- [x] Slice 5: hardening, wipe races, canary scan, release checks
- [x] Docs, CI, field test checklist
- [x] First push, CI passes on GitHub
- [x] Rules measured and improved on 500 invented messages, both models compared
- [x] Device tests on Android 13, 14, 15, 16 and 17
- [ ] Field test on a phone, see `docs/FIELD_TEST.md`

What was checked and what was not is in `docs/VERIFICATION.md`.

## Decisions

- The default branch is `master`, locally and on GitHub.
- Name: Chūi kanri. Application ID `io.github.arcbjorn.chuikanri`, debug builds add `.debug`.
- `core` is pure Kotlin so that every judgement is testable without a device.
- Questions are read by fixed rules in `QuestionReader`. A new wording goes into the table in `AskTest` first.
- No persistent search index. BM25 runs over rows that already passed scope and retention.
- Retention counts from the message time, so reposts never extend it.
- Two times count: when a message was sent decides retention and deadlines, when it reached the phone decides what is new.
  Slack holds mobile notifications back while a computer is in use, so the two can be far apart.
- A notification that Slack removed is a hint that the message was read somewhere. It lowers the order, never the status.
- Repeated groups in the rules are possessive (`*+`). Java follows other groups by recursion, and long texts ran out of stack.
- Unknown workspace means "never merge", not "assume the usual one".
- P0 needs a user rule with trusted sender, rotation, active word and incident ID.
- Real messages belong in a signed release build. A debug build opens its files to any computer that may debug the phone.
- No personal data in this repository: invented names and topics, no-reply commit address, commits made with `TZ=UTC`.
- The files with `holdout` in their name are only ever used for totals. Whoever looks at single mistakes in them needs new ones.
- What one person writes in a row is read as one thought, see `ItemDeriver.gather`. A remark joins a request only when the request does not
  say what it is about, or both name the same thing. Decisions, incidents and what the model takes for a request keep their own item.
- "Settled" is a hint. It lowers a request, says why, and never closes it. An end without a clear sign is ignored: a settled request that
  stays at the top costs a glance, an open one that sinks costs a colleague. Do not add phrases to find more ends. The first version did,
  looked perfect on its own examples and sank open requests in ordinary conversations. See `FollowUpTest` and `docs/BENCHMARK.md`.
- What no rule can tell is shown instead: "Sam wrote later: …", see `ItemDeriver.afterwards`. The role `LATER` is no source, no news and no
  identity, so it must stay out of counts, search words and everything that reopens an item. Asking the model for ends was tried and is worse.
- An answer by somebody else belongs to whatever was said last in that place, request or not. So requests to others are kept in mind too.
- "jonas can you restart it?" is for Jonas when Jonas wrote in that place before. Otherwise the owner is unclear, and it is not given to the user.
- A message that ends one matter and says something else as well keeps its own item. Otherwise the news would vanish with the item that the
  user already closed.
- `EvidenceRole.CONTEXT` does not count for the identity of an item. A choice about a remark must not pass to the request that follows it.
- A message that joins an item is news, so an item the user already closed opens again. Nothing may arrive unseen in a closed item.
- Messages with the same time are ordered by `seq`, the order in which they were stored.
- The rules stay in `Phrases.kt`, English only. A second round of tuning found only two more requests in unseen messages, so further patterns would mostly memorize the examples.
- Capture settings are read and applied under one lock, so an older refresh cannot reopen capture after a pause.
  Jobs are planned the same way.
- Reads go through `Records.watch` and `Records.unlessClosed`, because erasing closes the database under open screens.
- The model picks the likeliest word every time, so the same question is never asked twice. The second try is smaller.
- E2B is the recommended model. E4B was not better on unseen messages, see `docs/BENCHMARK.md`.
- Nothing the model says counts for a message that talks to a model, see `Phrases.TO_A_MODEL`. A clearer prompt had made E2B present such a message as a request.
- The brief is made before the analysis starts, from the rules. A slow model must not delay it.
- The model has a process of its own, `:model`. Native crashes, hangs and Android's memory limit cannot be caught in code, and they used to end capture as well.
  `ChuiApp` starts nothing there. The process is killed instead of closed, because closing can hang too.
- One more message must stay cheap: readings are cached, and `Records.derive` writes only what changed. See `LoadTest`.
- Whatever changes messages, the scope or the profile leaves a note in the same transaction, and `Records.settle` does the ranking that is owed.
  A process can end between any two steps, and nothing else would ever rank what was already stored.
- What the ranking depends on besides messages, settings and scope is the version of the app and the time zone. `Records.settle` notices when
  one of them has changed and ranks everything again.
- Items get their names in `ItemIdentity.assign`. No name may be given twice, or one item replaces the other in the database.
- Settings that do not fit on a full phone are held in memory by `Records.saveSettings`. Read them through `settingsNow` or the flow, never straight from the table.
- What the user decides runs in `Graph.scope`, not in the scope of a screen, so closing the app cannot stop it halfway.
- The clock of a phone can be wrong. `Graph.clock` is a `TrueClock`, which uses the time from the network when the two differ. Never read the time in any other way.
- `Records.correctTimes` moves times from the future back, only when the network time is known. Consent is never moved, only shrunk. A new column with a time that blocks something belongs there too.
- The file `settings.saved` vouches for the settings in the database. It is deleted when a change of capture or scope could not be saved, and without it capture is off at the next start (`CHANGE_LOST`).
- The jobs are not the only thing that makes a brief. `Refresher.catchUp` also runs when the screen turns on and after every message.
- A model that fails is asked again only in smaller parts, and what stays unread is counted on Today.
- Similar names count as the same person, but a similar workspace name is only suggested. A wrong guess there would widen the scope.
- An empty scope is a state of its own. "Listening" while everything is dropped would be a lie.
- Coverage is open only while a message could really be stored. Everything else is a gap with a reason.
- Rows of briefs outlive their messages by design, see `BriefPlanner.LOOKBACK`. Otherwise an evening brief is made again.
- On-demand mode is enforced in `Analyst`, not in its callers.
- arm64 only, and the release build is not minified.
- LiteRT-LM ships an HTTP updater. The app never calls it, and `scripts/check_apk.py` fails if that changes.

## Traps

- Raise the version in `BriefDatabase` together with a migration, and commit the new file in `app/schemas`. Build twice: the first test APK does not contain it yet.
- Android drops a notification that is cleared right after it was posted. A test that floods the app needs one that stays.
- The app blocks screenshots outside the demo. A black picture is not a crash. To look at a screen, take the flag out in a local build and never commit that.
- When the phone is full, SQLite ends the transaction itself and the rollback of Room hides the reason. `Records.transaction` keeps the first error.
- Compose needs compileSdk 37.1 or newer.
- SQLCipher's `execute` refuses PRAGMAs that return a row. Use `executeForString`.
- During a live Glance session `update` does not run `provideGlance` again. The widget collects flows inside `provideContent`.
- The desktop build of LiteRT-LM needs Java 25 or newer.
- With one user, `pm uninstall -k` removes a package for good. A test that needs it back has to install the file again.
- Device tests set the PIN 2468 on the emulator and remove it. After an aborted run: `adb shell locksettings clear --old 2468`.
