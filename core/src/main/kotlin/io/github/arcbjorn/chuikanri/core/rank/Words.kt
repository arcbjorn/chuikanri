package io.github.arcbjorn.chuikanri.core.rank

import java.text.Normalizer

/** Matching always happens on a normalized copy. The captured excerpt itself is never changed. */
object Words {
    private val invisible = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]")

    fun normalize(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(invisible, "")
        .replace('’', '\'')
        .replace('‘', '\'')

    /** Unicode-aware word boundaries: "Ada" does not match inside "Adage", "Canada" or "Adaña". */
    fun wordRegex(term: String): Regex = Regex(
        "(?<![\\p{L}\\p{N}_])" + Regex.escape(normalize(term.trim())) + "(?![\\p{L}\\p{N}_])",
        RegexOption.IGNORE_CASE,
    )

    fun containsWord(text: String, term: String): Boolean =
        term.isNotBlank() && wordRegex(term).containsMatchIn(normalize(text))

    /** Removes code blocks, quoted lines and quoted passages, which report someone else's words. */
    fun withoutQuotes(text: String): String = text
        .replace(Regex("```[\\s\\S]*?(```|$)"), " ")
        .replace(Regex("`[^`\\n]*`"), " ")
        .lines().filterNot { it.trimStart().startsWith(">") || it.trimStart().startsWith("&gt;") }.joinToString("\n")
        .replace(Regex("[\"“”«»][^\"“”«»\\n]{2,}[\"“”«»]"), " ")

    private val boundary = Regex("(?<=[.!?…])\\s+|\\n+|;\\s+")

    fun sentences(text: String): List<String> = text.split(boundary).map { it.trim() }.filter { it.isNotEmpty() }

    /** Crude suffix stripping. It only has to treat "reviews" and "review" alike, not to be linguistics. */
    fun stem(word: String): String {
        for (suffix in listOf("ing", "ed", "es", "s", "al", "e")) {
            if (word.length - suffix.length >= 4 && word.endsWith(suffix)) return word.dropLast(suffix.length).trimEnd('e')
        }
        return word
    }

    // Repeated groups are possessive ("*+") wherever nothing has to be given back. Java follows them without nested calls then,
    // so a long hostile message cannot use up the stack.
    private val tokens = Regex("[\\p{L}\\p{N}]+(?:['._-][\\p{L}\\p{N}]+)*+")

    fun tokens(text: String): List<String> = tokens.findAll(normalize(text).lowercase()).map { it.value }.toList()
}
