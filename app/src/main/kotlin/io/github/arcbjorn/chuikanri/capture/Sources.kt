package io.github.arcbjorn.chuikanri.capture

import android.content.Context
import android.content.pm.PackageManager
import io.github.arcbjorn.chuikanri.core.capture.SlackAdapter
import io.github.arcbjorn.chuikanri.core.capture.SourceAdapter
import io.github.arcbjorn.chuikanri.store.AppSettings

/** One app whose notifications may be read. Everything else is dropped by package name alone. */
class Source(
    val packageName: String,
    val label: String,
    val adapter: SourceAdapter,
    val trust: Trust,
    val enabled: (AppSettings) -> Boolean = { true },
)

sealed interface Trust {
    /** SHA-256 digests of acceptable signing certificates. */
    data class Certificates(val sha256: Set<String>) : Trust

    /** Signed with the same key as this app. Only the synthetic test publisher uses this. */
    data object SameSigner : Trust
}

enum class SourceCheck { VERIFIED, NOT_INSTALLED, WRONG_SIGNER }

object Sources {
    const val SLACK_PACKAGE = "com.Slack"

    /**
     * Slack publishes these for com.Slack at https://slack.com/.well-known/assetlinks.json. They were read
     * on 2026-12-24 and app.slack.com listed the same four. If Slack rotates to a new key, capture stops
     * with a visible message until this list is updated.
     */
    private val slackCertificates = setOf(
        "6FD35AF273FFDCAB305A17145566DDE1E1D1F2CA2415A8BAAEE8A65128E4D0DE",
        "33533619756E8701A82E7887565B152DC348188711EBB5C48D073B2C942F7E41",
        "776F869A03A0254CB5C93E872184118A58F749A00EB460E807C1136FE55B757E",
        "AA9F1D13D210C26E3252A4AD7671FEABA8575A3DAF3003B4A026E8062002BF68",
    )

    val slack = Source(SLACK_PACKAGE, "Slack", SlackAdapter(), Trust.Certificates(slackCertificates))

    /** Build-specific sources. The release build has none, see src/release. */
    val all: List<Source> = listOf(slack) + BuildSources.extra

    /** True only in debug builds, which know the synthetic publisher. */
    val hasTestSource: Boolean get() = BuildSources.extra.isNotEmpty()

    fun verify(context: Context, source: Source): SourceCheck {
        val pm = context.packageManager
        val installed = try {
            pm.getPackageInfo(source.packageName, PackageManager.PackageInfoFlags.of(0)).applicationInfo?.enabled == true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        if (!installed) return SourceCheck.NOT_INSTALLED
        val trusted = when (val trust = source.trust) {
            is Trust.Certificates -> trust.sha256.any { pm.hasSigningCertificate(source.packageName, it.hexToByteArray(HexFormat.UpperCase), PackageManager.CERT_INPUT_SHA256) }
            Trust.SameSigner -> pm.checkSignatures(context.packageName, source.packageName) == PackageManager.SIGNATURE_MATCH
        }
        return if (trusted) SourceCheck.VERIFIED else SourceCheck.WRONG_SIGNER
    }
}
