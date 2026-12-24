# Local model

The app works without a model. Rules sort messages, and Ask searches words. A model adds shorter wording, finds
requests that the rules miss and answers questions with sources.

## Get the file

Download on a computer. The app itself has no network access. E4B is larger and slower and was not better in the
[benchmark](BENCHMARK.md), so take E2B.

| Model | File | Size | SHA-256 |
|---|---|---|---|
| Gemma 4 E2B, recommended | `gemma-4-E2B-it.litertlm` | 2,481,831,936 bytes | `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415` |
| Gemma 4 E4B | `gemma-4-E4B-it.litertlm` | 3,486,040,064 bytes | `5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d` |

Both are on Hugging Face under `litert-community`, licensed Apache-2.0. These links name the exact revisions:

```sh
curl -LO https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm
curl -LO https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/gemma-4-E4B-it.litertlm
shasum -a 256 gemma-4-E2B-it.litertlm
```

## Put it on the phone

1. Copy the file to Downloads, by cable or with `adb push gemma-4-E2B-it.litertlm /sdcard/Download/`.
2. In the app, open Settings, Local model, Choose a file.
3. Wait. The app copies the file, compares its hash with the published one, loads it and reads one invented message. Only then does it replace an earlier model.
4. Delete the copy in Downloads.

Keep about 3.5 GB free for E2B and 4.5 GB for E4B while importing.

A different `.litertlm` file needs the SHA-256 that its publisher lists. A hash you calculate from the file yourself proves nothing about where it came from.

## How it runs

- LiteRT-LM 0.21.0, on the GPU first. If the GPU cannot load the model or fails a short test, the CPU is used. The NPU is not used.
- One conversation per context, greedy decoding, output limited by a JSON schema and then checked again by the app.
- An answer that can no longer become valid JSON is stopped at once. The messages are then asked about once more, in two halves. What still has no usable answer keeps its result from the rules, and Today says how many messages that are.
- A message that makes the model fail does not hold up the other conversations. It is tried again last, then left to the rules.
- The model is loaded when there is something to read and released after a minute without work, or when Android asks for memory.
- It runs in a process of its own. If the runtime crashes, hangs or takes more memory than Android allows an app, only that process ends. Messages are still captured, the CPU gets the next try when it was the GPU, and a message that ends the process twice is left to the rules.
- Android 17 limits the memory of an app by the memory of the phone. According to [Android's documentation](https://source.android.com/docs/core/perf/memory-limiter) an app in the background may use 1 GB on a phone with 4 GB, 3 GB with 8 GB, 4 GB with 12 GB and 5 GB with 16 GB, and twice that or a little less while it is on the screen. On the CPU of an emulator, E2B needed about 0.5 GB of that, because the file with the weights hardly counts. The GPU of a real phone was not measured.
- The first time after a start of the app, the GPU has to copy an invented sentence without a mistake. Some drivers do not fail but garble letters and digits, and then the CPU is used.
- It waits while the battery is at 20 percent or less, in battery saver, when the phone is warm or when less than 1.5 GB of memory is free. A manual refresh goes on down to 5 percent and in battery saver, and only stops when the phone is hot.
