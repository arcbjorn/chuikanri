package io.github.arcbjorn.chuikanri.capture

import io.github.arcbjorn.chuikanri.core.capture.SlackAdapter

/** Lets debug builds read the synthetic publisher from this repository, once it is switched on in settings. */
internal object BuildSources {
    val extra: List<Source> = listOf(
        Source(
            packageName = "io.github.arcbjorn.chuikanri.publisher",
            label = "Synthetic publisher",
            adapter = SlackAdapter("synthetic"),
            trust = Trust.SameSigner,
            enabled = { it.acceptSyntheticPublisher },
        ),
    )
}
