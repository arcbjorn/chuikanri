package io.github.arcbjorn.chuikanri

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import io.github.arcbjorn.chuikanri.core.capture.NotificationSnapshot
import io.github.arcbjorn.chuikanri.core.capture.SlackAdapter
import io.github.arcbjorn.chuikanri.core.capture.SnapshotMessage
import io.github.arcbjorn.chuikanri.core.inference.ComputeBackend
import io.github.arcbjorn.chuikanri.core.inference.Generation
import io.github.arcbjorn.chuikanri.core.inference.GenerationRequest
import io.github.arcbjorn.chuikanri.core.inference.LocalInferenceEngine
import io.github.arcbjorn.chuikanri.core.model.Profile
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.model.ModelHost
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.BriefDatabase
import io.github.arcbjorn.chuikanri.store.CaptureSettings
import io.github.arcbjorn.chuikanri.store.KeyVault
import io.github.arcbjorn.chuikanri.store.Period
import io.github.arcbjorn.chuikanri.store.Records
import io.github.arcbjorn.chuikanri.store.Store
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

val target: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

/** The app's own context with every directory moved elsewhere, so tests never share files with the running app. */
class Sandbox(name: String = UUID.randomUUID().toString().take(8)) : ContextWrapper(target.applicationContext), AutoCloseable {
    private val root = File(target.cacheDir, "sandbox-$name").apply { mkdirs() }
    private val alias = "test.$name"
    private fun dir(name: String) = File(root, name).apply { mkdirs() }

    override fun getApplicationContext(): Context = this
    override fun getDatabasePath(name: String): File = File(dir("databases"), name)
    override fun getNoBackupFilesDir(): File = dir("no_backup")
    override fun getCacheDir(): File = dir("cache")
    override fun getCodeCacheDir(): File = dir("code_cache")
    override fun getFilesDir(): File = dir("files")
    override fun getDataDir(): File = root

    fun vault() = KeyVault(this, alias)
    fun store() = Store(this, vault())
    fun files(): List<File> = root.walkTopDown().filter { it.isFile }.toList()

    override fun close() {
        vault().destroy()
        root.deleteRecursively()
    }
}

/** Fills the phone, as far as this database can tell. */
fun Records.limit(pages: Long) {
    val db = Records::class.java.getDeclaredField("db").apply { isAccessible = true }.get(this) as BriefDatabase
    // A transaction runs on the connection that writes, and the limit belongs to one connection.
    db.runInTransaction { db.openHelper.writableDatabase.query("PRAGMA max_page_count = $pages").use { it.moveToFirst() } }
}

class TestClock(@Volatile var now: Instant = Instant.now()) : Clock() {
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    override fun instant(): Instant = now
    fun advance(by: Duration) { now = now.plus(by) }
}

val ADAPTER = SlackAdapter("test")

fun capturing(now: Instant, hours: Long = 72, change: (AppSettings) -> AppSettings = { it }) = change(
    AppSettings(
        onboarded = true, policyAcknowledgedAt = 1, profile = Profile(aliases = listOf("Ada")), scope = Scope(ScopeMode.ALL_ON_PROFILE),
        capture = CaptureSettings(listOf(Period(now.minus(Duration.ofHours(hours)).toEpochMilli()))),
    ),
)

fun dm(text: String, at: Instant, sender: String = "Mika", key: String = "k-$sender", workspace: String? = "Acme") = NotificationSnapshot(
    sourceId = "test", key = key, groupKey = null, shortcutId = null, postTime = at, whenTime = null, title = sender, isGroupConversation = false,
    subText = workspace, messages = listOf(SnapshotMessage(sender, text, at, false)),
)

const val PASSES_THE_TEST = """{"items":[{"kind":"request","summary":"Review PR 7","owner":"self","deadline_text":"today","evidence":[{"id":"n1","quote":"${ModelHost.SELF_TEST}"}]}]}"""

/** Answers from a script, except for the test of the model itself. Test only, the app has no way to reach it. */
class ScriptedEngine(private val passes: Boolean = true, private val answer: suspend (GenerationRequest) -> String) : LocalInferenceEngine {
    override val modelName = "Scripted"
    override val backend = ComputeBackend.CPU
    val requests = java.util.Collections.synchronizedList(ArrayList<GenerationRequest>())
    @Volatile var closed = false

    override suspend fun generate(request: GenerationRequest): Generation {
        if (passes && ModelHost.SELF_TEST in request.user) return Generation(PASSES_THE_TEST, null, null, 1, true)
        requests += request
        return Generation(answer(request), null, null, 1, true)
    }

    override fun close() { closed = true }
}
