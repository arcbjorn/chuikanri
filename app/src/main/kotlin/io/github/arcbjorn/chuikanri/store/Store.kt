package io.github.arcbjorn.chuikanri.store

import android.content.Context
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.security.keystore.KeyPermanentlyInvalidatedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicLong

enum class StoreProblem { KEY_MISSING, KEY_UNUSABLE, DATABASE_UNREADABLE }

sealed interface StoreState {
    data object Closed : StoreState

    /** No database yet. Nothing has been set up or captured. */
    data object FirstRun : StoreState
    data class Open(val records: Records, val generation: Long) : StoreState
    data class Unavailable(val problem: StoreProblem) : StoreState
    data object Erasing : StoreState
}

/**
 * Owns the encrypted database. Every write names the generation it belongs to. Erasing raises the
 * generation first, so work that was already running can finish but can no longer write.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Store(private val context: Context, private val vault: KeyVault = KeyVault(context)) {
    private val mutex = Mutex()
    private val generation = AtomicLong(1)
    private val mutable = MutableStateFlow<StoreState>(StoreState.Closed)
    private val eraseMarker = File(context.noBackupFilesDir, "erase.pending")

    private val full = MutableStateFlow(false)

    val state: StateFlow<StoreState> = mutable

    /** A write failed because the phone has no space left, and no message could be stored since. */
    val outOfSpace: StateFlow<Boolean> = full

    /** Small changes can still fit when a message does not, so only a stored message proves that there is room. */
    fun foundSpace() {
        full.value = false
    }
    val currentGeneration: Long get() = generation.get()

    /** Settings as seen by everyone. Without a database these are the first-run defaults, with capture off. */
    val settings: Flow<AppSettings> = state.flatMapLatest { s ->
        if (s is StoreState.Open) s.records.watch { settings() }.map(SettingsCodec::decode) else flowOf(AppSettings())
    }.distinctUntilChanged()

    suspend fun settingsNow(): AppSettings = openRecords()?.let { r -> r.unlessClosed(AppSettings()) { SettingsCodec.decode(r.dao.settingsNow()) } } ?: AppSettings()

    /** Opens an existing store. Never creates one, so the listener alone leaves no trace before opt-in. */
    suspend fun openRecords(): Records? {
        (state.value as? StoreState.Open)?.let { return it.records }
        return withContext(Dispatchers.IO) { mutex.withLock { openLocked(create = false) } }
    }

    suspend fun createRecords(): Records? = withContext(Dispatchers.IO) { mutex.withLock { openLocked(create = true) } }

    private suspend fun openLocked(create: Boolean): Records? {
        when (val s = mutable.value) {
            is StoreState.Open -> return s.records
            StoreState.Erasing -> return null
            else -> Unit
        }
        // A wipe that was cut off by a restart is finished before anything is read.
        if (eraseMarker.exists()) deleteEverything()

        val file = context.getDatabasePath(BriefDatabase.FILE)
        val key = try {
            when {
                vault.exists -> vault.open()
                file.exists() -> return unavailable(StoreProblem.KEY_MISSING)
                create -> vault.create()
                else -> {
                    mutable.value = StoreState.FirstRun
                    return null
                }
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            return unavailable(StoreProblem.KEY_UNUSABLE)
        } catch (_: GeneralSecurityException) {
            return unavailable(StoreProblem.KEY_UNUSABLE)
        }
        val db = Encrypted.open(context, key)
        return try {
            val salt = saltFrom(key)
            key.fill(0)
            val records = Records(db, salt)
            records.dao.settingsNow()
            mutable.value = StoreState.Open(records, generation.get())
            records
        } catch (_: SQLiteException) {
            runCatching { db.close() }
            unavailable(StoreProblem.DATABASE_UNREADABLE)
        }
    }

    private fun unavailable(problem: StoreProblem): Records? {
        mutable.value = StoreState.Unavailable(problem)
        return null
    }

    /** Clears an earlier failure so that the next open tries again. */
    suspend fun retry() {
        mutex.withLock { if (mutable.value is StoreState.Unavailable) mutable.value = StoreState.Closed }
        openRecords()
    }

    /**
     * Runs [block] only while [expected] is still the current generation and holds off erasing until it is
     * done. Returns null when the write came too late or found no space, see [outOfSpace].
     */
    suspend fun <T : Any> write(expected: Long, block: suspend (Records) -> T): T? = mutex.withLock {
        val open = mutable.value as? StoreState.Open ?: return null
        if (generation.get() != expected || open.generation != expected) return null
        try {
            block(open.records)
        } catch (_: SQLiteFullException) {
            full.value = true
            null
        }
    }

    /** Creates the store on first use. Returns null when [expected] is no longer current, for example after erasing. */
    suspend fun update(expected: Long = currentGeneration, change: (AppSettings) -> AppSettings): AppSettings? {
        if (expected != currentGeneration) return null
        createRecords() ?: return null
        return write(expected) { records ->
            change(SettingsCodec.decode(records.dao.settingsNow())).also { records.dao.putSettings(SettingsRow(json = SettingsCodec.encode(it))) }
        }
    }

    /**
     * Erases everything this app stored. The generation changes before anything else, so a late writer finds
     * the door closed. A marker file makes sure a crash in the middle cannot leave half of the data behind.
     */
    suspend fun erase(before: suspend () -> Unit) = withContext(NonCancellable + Dispatchers.IO) {
        generation.incrementAndGet()
        eraseMarker.createNewFile()
        before()
        mutex.withLock {
            val open = mutable.value as? StoreState.Open
            mutable.value = StoreState.Erasing
            runCatching { open?.records?.close() }
            deleteEverything()
            mutable.value = StoreState.FirstRun
        }
    }

    private fun deleteEverything() {
        // Without the key the remaining bytes are unreadable, so it goes first.
        vault.destroy()
        Encrypted.files(context).forEach { it.delete() }
        ErasableFiles.all(context).forEach { it.deleteRecursively() }
        eraseMarker.delete()
    }

    private fun saltFrom(key: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").run {
            update("chuikanri.salt".toByteArray())
            digest(key).joinToString("") { "%02x".format(it) }
        }
}

/** Every place outside the database where this app leaves files. */
object ErasableFiles {
    fun models(context: Context) = File(context.noBackupFilesDir, "models")
    fun modelCache(context: Context) = File(context.noBackupFilesDir, "model-cache")

    fun all(context: Context): List<File> = listOf(
        models(context), modelCache(context), context.cacheDir, context.codeCacheDir,
        File(context.filesDir, "datastore"), File(context.dataDir, "shared_prefs"),
    ).flatMap { dir ->
        // Keep the directories Android created and empty them.
        if (dir == context.cacheDir || dir == context.codeCacheDir) dir.listFiles()?.toList().orEmpty() else listOf(dir)
    }
}
