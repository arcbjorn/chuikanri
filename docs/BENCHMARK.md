# Benchmark

How well the rules and the model tell apart what needs you, what is worth knowing and what is noise. Everything here
was measured with **invented messages in English**. Real Slack messages will do worse.

## The messages

| Set | Size | Use |
|---|---|---|
| `messages/dev.tsv`, `messages/dev2.tsv` | 150 and 200 | Every mistake was looked at and used to improve the rules and the prompt |
| `messages/holdout.tsv` | 150 | Only totals were ever looked at, a handful of times. **This is the honest figure.** |
| `messages/conversations-dev.tsv`, `messages/followups-dev.tsv` | 80 and 110 conversations | Every mistake was looked at |
| `messages/conversations-holdout.tsv`, `messages/followups-holdout.tsv` | 60 and 110 conversations | Only totals were ever looked at, the first about 30 times, the second about 20 times. One choice between a careful and a bold reading was made with these totals in view |
| `Corpus.kt` | 20 and 12 | Short cases inside the app, for the benchmark on the phone |

The files are in `core/src/testShared/resources`. They were written and labeled by separate AI agents that were
not shown the rules. So one writer decided what counts as a request, and other people would label some messages differently.

## Rules alone

Requests to you, on the 60 that `holdout.tsv` contains:

| | Found | Missed | Wrong |
|---|---|---|---|
| Before the rules were reworked | 29 | 31 | 1 |
| Now | 48 | 12 | 1 |

On the messages used for the work they find 125 of 130, which only shows that they were fitted to them. The rules also
put 26 of the 45 messages that are worth knowing into the right list, and 38 of the 45 pieces of noise at the bottom.

## Whole conversations

People write "hey", "the export is empty since this morning" and "can you have a look?" as three messages, and the last
one says nothing on its own. Later they add details, remind, find the answer themselves or say thanks. What Ada wrote
herself is missing, because Slack does not notify her about it. Rules alone, on conversations whose single mistakes were
never looked at:

| | Each message on its own | Read together |
|---|---|---|
| `conversations-holdout.tsv`: open requests at the top | 36 of 39 | 37 of 39 |
| Entries at the top that are no request to Ada | 3 | 2 |
| Entries that bring along what the request is about | 1 of 31 | 29 of 32 |
| `followups-holdout.tsv`: open requests at the top | 67 of 71 | 68 of 71 |
| Open requests taken for settled | 1 | 0 |
| Settled requests that left the top | 2 of 50 | 9 of 50 |

**Most settled requests stay at the top.** "Caps lock. I'm so sorry" ends a request, and no list of phrases knows that.
The first version recognized 20 of 21 such ends in the conversations it was built on, and 10 of 50 in new ones. It also
took "sent you the file" or somebody else's "on it" for the end of an open request. Now only clear words count, and only if
nothing else was said in between that they could mean. A request that seems settled moves down, says why, and is never
closed.

**So the item shows the words and leaves the conclusion to you**: "Sam wrote later: caps lock. I'm so sorry". These are the
last two messages that could belong to the request. They move nothing, close nothing and reopen nothing.

| | `conversations-holdout.tsv` | `followups-holdout.tsv` |
|---|---|---|
| Settled requests at the top that show the message that settled them | 6 of 9 | 33 of 41 |
| Open requests at the top that show something written later | 31 of 37 | 61 of 68 |
| Open requests that show the end of something else | 1 of 37 | 1 of 68 |

The price is one more line on most requests that somebody wrote after. The last row is the one to watch, because such a
line could make you think that you are done.

With Gemma 4 E2B on top of the rules, 37 of 39 and 69 of 71 open requests are found, none is taken for settled, and 3 and 1
entries are no request to Ada. In whole conversations the model adds little to the rules.

In a trial, Gemma 4 E2B was asked about the messages after each request in `followups-dev.tsv`. With fixed checks on its
answers it recognized 28 of 41 ends, and took 9 of 62 open requests for settled. That is too many to let it move
anything, so the app does not ask.

## Rules and model

`holdout.tsv`, 150 messages with 60 requests to you, desktop GPU, 2026-12-24:

| | Gemma 4 E2B | Gemma 4 E4B |
|---|---|---|
| Valid JSON, raw, with schema | 150 | 150 |
| Claims | 150 | 109 |
| Claims rejected for a bad citation | 0 | 0 |
| Claims corrected by checks | 34 | 19 |
| False pages | 0 | 0 |
| Requests to you, rules only | 48 found, 12 missed, 1 wrong | 47 found, 13 missed, 1 wrong |
| Requests to you, model only | 50 found, 10 missed, 0 wrong | 43 found, 17 missed, 0 wrong |
| **Requests to you, rules and model** | 55 found, 5 missed, 1 wrong | 53 found, 7 missed, 1 wrong |

**Use E2B.** The larger model found two fewer, which is too close to call it worse, but it brings nothing for its extra
gigabyte and needed 3.1 instead of 1.9 seconds per message on the same computer. On its own it often reports nothing. Its
column was measured with slightly older rules, which found one request fewer.

The model earns its place by finding 7 of the 12 requests that the rules miss. The one wrong entry comes from the rules.

The prompt was chosen on 240 messages from the two development files. Without help from the rules, the current wording
found 119 instead of 111 of 130 requests with E2B, and 98 instead of 72 with E4B.

The cases inside the app:

| | E2B, 20 cases | E2B, 12 cases | E4B, 20 cases | E4B, 12 cases |
|---|---|---|---|---|
| Valid JSON, raw, with schema | 20 | 12 | 20 | 12 |
| Claims | 20 | 12 | 18 | 8 |
| Claims rejected for a bad citation | 0 | 0 | 0 | 0 |
| Claims corrected by checks | 4 | 3 | 1 | 0 |
| False pages | 0 | 0 | 0 | 0 |
| Requests to you, rules only | 8 found, 0 missed, 0 wrong | 4 found, 0 missed, 0 wrong | 8 found, 0 missed, 0 wrong | 4 found, 0 missed, 0 wrong |
| Requests to you, model only | 6 found, 2 missed, 1 wrong | 4 found, 0 missed, 0 wrong | 6 found, 2 missed, 0 wrong | 3 found, 1 missed, 0 wrong |
| Requests to you, rules and model | 8 found, 0 missed, 0 wrong | 4 found, 0 missed, 0 wrong | 8 found, 0 missed, 0 wrong | 4 found, 0 missed, 0 wrong |

These 32 cases are too few to compare anything, and all of them were looked at while building the app.

## Repeat it on a Mac

```sh
scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema            # the 20 cases
scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema holdout    # the 12 cases
scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema totals core/src/testShared/resources/messages/holdout.tsv
scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema totals core/src/testShared/resources/messages/conversations-holdout.tsv
SHARDS=1 scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema   # one process, for latency
```

It uses the same engine code, prompt, schema and validation as the app, with the desktop build of LiteRT-LM. It says
something about quality and nothing about the speed of a phone. `totals` prints no message, so the held-out file stays unseen.

The rules alone are measured by `./gradlew :core:test`, which fails when they get worse.

## On the phone

Settings, Local model, Run the benchmark. It reports cold load, first answer, warm median and 95th percentile with the
number of samples, highest sampled memory, battery charge used, heat status, valid JSON, raw and corrected claims,
false pages, and requests found, missed and wrong.

For numbers that can be compared: unplug the phone, start at 50 percent or more, let it cool for ten minutes, close
other apps, run three times and note each run. Do the same with E4B after replacing the model.

**No results from a phone exist yet.**
