package io.github.arcbjorn.chuikanri.core.inference

/**
 * Follows a streamed JSON object and says when reading on is pointless. A schema cannot prevent every bad
 * answer: Gemma may forget to close a quote, run on inside it and then write blanks up to the output limit.
 * This only saves time. What was read is parsed and validated as before.
 */
class JsonGuard {
    private val kept = StringBuilder()
    private var depth = 0
    private var inString = false
    private var escaped = false
    private var blanks = 0
    private var closed = false

    /** Everything up to the end of the object. */
    val text: String get() = kept.toString()

    /** Returns false when the object is broken, or when it has ended and more text follows. */
    fun accept(chunk: String): Boolean = chunk.all(::accept)

    private fun accept(c: Char): Boolean {
        blanks = if (!inString && c.isWhitespace()) blanks + 1 else 0
        if (blanks > MAX_BLANKS) return false
        if (closed) return blanks > 0
        kept.append(c)
        when {
            escaped -> escaped = false
            inString -> when {
                c == '\\' -> escaped = true
                c == '"' -> inString = false
                // JSON has to write line breaks and tabs as escapes.
                c < ' ' -> return false
            }
            c == '"' -> inString = true
            c == '{' || c == '[' -> depth++
            c == '}' || c == ']' -> {
                depth--
                closed = depth == 0
            }
            // Punctuation, numbers, true, false and null.
            else -> return c.isWhitespace() || c in "+-.:," || c in '0'..'9' || c in 'a'..'z' || c == 'E'
        }
        return depth >= 0
    }

    private companion object {
        const val MAX_BLANKS = 64
    }
}
