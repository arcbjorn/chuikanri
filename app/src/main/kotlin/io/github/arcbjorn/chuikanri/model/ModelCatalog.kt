package io.github.arcbjorn.chuikanri.model

/** A model whose digest its publisher lists. Only these are recognized without a hash from the user. */
data class KnownModel(
    val name: String,
    val fileName: String,
    val repository: String,
    val revision: String,
    val bytes: Long,
    val sha256: String,
    val license: String,
) {
    val page: String get() = "huggingface.co/$repository"
}

object ModelCatalog {
    const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    const val MIN_BYTES = 1L * 1024 * 1024

    /** First bytes of every .litertlm container. */
    val MAGIC = "LITERTLM".toByteArray(Charsets.US_ASCII)

    /** Sizes and digests are the LFS entries of these exact revisions, read on 2026-12-24. */
    val known = listOf(
        KnownModel(
            name = "Gemma 4 E2B", fileName = "gemma-4-E2B-it.litertlm", repository = "litert-community/gemma-4-E2B-it-litert-lm",
            revision = "c6a1202a829ddd234650c1adaebfa7215c935c8b", bytes = 2_481_831_936,
            sha256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415", license = "Apache-2.0",
        ),
        KnownModel(
            name = "Gemma 4 E4B", fileName = "gemma-4-E4B-it.litertlm", repository = "litert-community/gemma-4-E4B-it-litert-lm",
            revision = "b36a48015f01c40eb6f973fc4dd3b7e67d1f734e", bytes = 3_486_040_064,
            sha256 = "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d", license = "Apache-2.0",
        ),
    )

    fun byHash(sha256: String): KnownModel? = known.firstOrNull { it.sha256.equals(sha256, ignoreCase = true) }

    fun isHash(text: String): Boolean = text.trim().matches(Regex("[0-9a-fA-F]{64}"))
}
