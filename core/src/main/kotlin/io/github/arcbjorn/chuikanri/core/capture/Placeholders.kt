package io.github.arcbjorn.chuikanri.core.capture

/** Recognizes text that stands in for a message. It is missing content, not a message. */
object Placeholders {
    /** What a snapshot says where Android itself replaced the text, whatever the language. */
    const val HIDDEN = "Sensitive notification content hidden"

    private val hidden = listOf(
        Regex("(you have |you've got |you got )?(a )?new (message|notification|activity)( (from|in) .{1,80})?"),
        Regex("(sent|sent you) a (new )?message"),
        Regex(".{1,60} (sent|sent you) a (new )?message"),
        Regex("(sensitive )?(notification )?content (is )?hidden( by .{1,60})?"),
        Regex("sensitive notification content hidden"),
        Regex("contents? hidden"),
        Regex("message preview (is )?(hidden|unavailable|disabled)"),
        Regex("this (message|content) (is|can't be|cannot be) (hidden|shown|displayed)( .{0,60})?"),
        Regex("(tap|open slack|open the app) to view( .{0,60})?"),
    )

    private val countOnly = listOf(
        Regex("\\d{1,4}\\+? (new |unread )?(messages?|notifications?|mentions?|replies|conversations?)( (from|in) .{1,80})?"),
        Regex("\\d{1,4}\\+? (new |unread )?messages? (from|in) \\d{1,4} (conversations?|channels?|chats?|people)"),
        Regex("\\+ ?\\d{1,4} more"),
    )

    private fun canonical(text: String) = text.trim().trimEnd('.', '!', '…').replace(Regex("\\s+"), " ").lowercase()

    fun isHidden(text: String): Boolean = canonical(text).let { t -> hidden.any { it.matches(t) } }

    fun isCountOnly(text: String): Boolean = canonical(text).let { t -> countOnly.any { it.matches(t) } }
}
