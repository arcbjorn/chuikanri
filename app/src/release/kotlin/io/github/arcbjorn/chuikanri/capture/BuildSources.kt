package io.github.arcbjorn.chuikanri.capture

/** Release builds read Slack and nothing else. */
internal object BuildSources {
    val extra: List<Source> = emptyList()
}
