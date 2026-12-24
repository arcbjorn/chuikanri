# Benchmark

Two separate measurements with the same 32 invented cases: 20 that were used while building the rules, 12 held out.

## On the phone

Settings, Local model, Run the benchmark. It reports cold load, first answer, warm median and 95th percentile with the
number of samples, highest sampled memory, battery charge used, heat status, valid JSON, raw and corrected claims,
false pages, and requests found, missed and wrong.

For numbers that can be compared: unplug the phone, start at 50 percent or more, let it cool for ten minutes, close
other apps, run three times and note each run. Do the same with E4B after replacing the model.

**No results from a phone exist yet.**

## On a Mac

```sh
scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema            # 20 development cases
scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema holdout    # 12 held-out cases
SHARDS=1 scripts/eval.sh /path/to/gemma-4-E2B-it.litertlm gpu schema   # one process, for latency
```

It uses the same engine code, prompt, schema and validation as the app, with the desktop build of LiteRT-LM. It says
something about quality and nothing about the speed of a phone.

Gemma 4 E2B on 2026-12-24, desktop GPU:

| | Development, 20 cases | Held out, 12 cases |
|---|---|---|
| Valid JSON, raw, with schema | 20 | 12 |
| Claims | 20 | 12 |
| Claims rejected for a bad citation | 1 | 0 |
| Claims corrected by checks | 5 | 3 |
| False pages | 0 | 0 |
| Requests to you, rules only | 7 found, 1 missed, 0 wrong | 3 found, 1 missed, 0 wrong |
| Requests to you, rules and model | 7 found, 1 missed, 0 wrong | 4 found, 0 missed, 0 wrong |

The missed request is "Ada has to sign off on it first", which the model gave to somebody else. The rejected claim quoted
a message with a different name in it. The check compares every quote with the original and threw it away.

An earlier version of these cases used other names and topics. There the model found all 8 development requests and had
no claim rejected. So a changed name alone can move a figure by one, which shows how little 32 cases can prove.
Without the schema, that version gave valid JSON in 13 of 20 cases.

Read the held-out column with care. In the first run the model found 3 of 4. The miss exposed a mistake in a check that
removed the owner of a request, the mistake was fixed, and the table shows the run after that. The cases are therefore no
longer unseen. All of them are short, invented and in English, so real Slack messages will do worse.
