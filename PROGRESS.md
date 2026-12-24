# Progress

Working notes for whoever picks this up next, including a fresh context window.

## Milestones

- [x] Toolchain: SDK 37, Gradle 9.9.4, AGP 9.5.3, Kotlin 2.4.21, versions resolved from Maven
- [x] Core logic: parsing, reconciliation, scope, ranking, incidents, deadlines, validation, scheduling
- [ ] Real model evaluation on the Mac (`:eval`)
- [ ] Slice 1: synthetic notification to encrypted store to ranked screen
- [ ] Slice 2: live capture controls, onboarding, app lock
- [ ] Slice 3: model import, inference, evidence validation
- [ ] Slice 4: briefings, Ask, widget, alerts, scheduling
- [ ] Slice 5: hardening, wipe races, canary scan, release checks
- [ ] Docs, CI, field test checklist

## Decisions

- The default branch is `master`, locally and on GitHub.
- Name: Chūi kanri. Application ID `io.github.arcbjorn.chuikanri`, debug builds add `.debug`.
- `core` is pure Kotlin so that every judgement is testable without a device.
- No persistent search index. BM25 runs over rows that already passed scope and retention.
- Retention counts from the message time, so reposts never extend it.
- Unknown workspace means "never merge", not "assume the usual one".
- P0 needs a user rule with trusted sender, rotation, active word and incident ID.
- Nothing is pushed. The GitHub repository exists and is empty.
