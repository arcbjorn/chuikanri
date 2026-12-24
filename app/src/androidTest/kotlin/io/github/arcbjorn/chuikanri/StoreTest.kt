package io.github.arcbjorn.chuikanri

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.arcbjorn.chuikanri.capture.CaptureController
import io.github.arcbjorn.chuikanri.core.model.Scope
import io.github.arcbjorn.chuikanri.core.model.ScopeMode
import io.github.arcbjorn.chuikanri.core.model.WorkspaceRule
import io.github.arcbjorn.chuikanri.core.schedule.CaptureState
import io.github.arcbjorn.chuikanri.store.AppSettings
import io.github.arcbjorn.chuikanri.store.BriefDatabase
import io.github.arcbjorn.chuikanri.store.CaptureSettings
import io.github.arcbjorn.chuikanri.store.Encrypted
import io.github.arcbjorn.chuikanri.store.SettingsCodec
import io.github.arcbjorn.chuikanri.store.StoreProblem
import io.github.arcbjorn.chuikanri.store.StoreState
import io.github.arcbjorn.chuikanri.ui.Reader
import java.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class StoreTest {
    private val box = Sandbox()
    private val now = Instant.now()
    private val main get() = box.getDatabasePath(BriefDatabase.FILE)

    @After fun clean() = box.close()

    private suspend fun filled(text: String = "Ada, please review ZQXSTORE today") = box.store().also { store ->
        checkNotNull(store.update { capturing(now) }) { "store did not open: ${store.state.value}" }
        store.write(store.currentGeneration) { r ->
            r.ingest(dm(text, now), ADAPTER, capturing(now), now)
            r.deriveAll(capturing(now), now, ZoneOffset.UTC)
        }
    }

    @Test fun nothingIsCreatedBeforeTheUserSetsSomething() = runBlocking {
        val store = box.store()
        assertNull(store.openRecords())
        assertEquals(StoreState.FirstRun, store.state.value)
        assertFalse(store.settingsNow().capture.enabled)
        assertEquals(emptyList<File>(), box.files())
    }

    @Test fun reopensWithTheWrappedKeyAndKeepsNoPlaintext() = runBlocking {
        filled()
        // The first store is still open, so its write-ahead log is on disk as well.
        val second = box.store()
        val records = second.openRecords()!!
        assertEquals("Ada, please review ZQXSTORE today", records.dao.observations(Instant.EPOCH, 10).single().text)
        assertEquals(listOf("Ada"), second.settingsNow().profile.aliases)
        assertTrue(box.files().any { it.name == "brief.db-wal" })
        for (file in box.files()) {
            val bytes = file.readBytes().toString(Charsets.ISO_8859_1)
            for (secret in listOf("ZQXSTORE", "SQLite format 3", "CREATE TABLE", "Mika", "aliases")) assertFalse("$secret in ${file.name}", secret in bytes)
        }
    }

    @Test fun missingKeyIsReportedAndDeletesNothing() = runBlocking {
        filled()
        File(box.noBackupFilesDir, "database.key").delete()
        val before = main.readBytes()
        val store = box.store()
        assertNull(store.createRecords())
        assertEquals(StoreState.Unavailable(StoreProblem.KEY_MISSING), store.state.value)
        assertArrayEquals(before, main.readBytes())
        assertNull(store.update { it.copy(retentionHours = 6) })
    }

    @Test fun lostKeystoreEntryIsReportedAndDeletesNothing() = runBlocking {
        filled()
        val wrapped = File(box.noBackupFilesDir, "database.key").readBytes()
        box.vault().destroy()
        File(box.noBackupFilesDir, "database.key").writeBytes(wrapped)
        val before = main.readBytes()
        val store = box.store()
        assertNull(store.createRecords())
        assertEquals(StoreState.Unavailable(StoreProblem.KEY_UNUSABLE), store.state.value)
        assertArrayEquals(before, main.readBytes())
    }

    @Test fun damagedDatabaseIsReportedAndDeletesNothing() = runBlocking {
        filled()
        Encrypted.files(box).drop(1).forEach { it.delete() }
        val garbage = ByteArray(40_000) { (it * 31).toByte() }
        main.writeBytes(garbage)
        val store = box.store()
        assertNull(store.createRecords())
        assertEquals(StoreState.Unavailable(StoreProblem.DATABASE_UNREADABLE), store.state.value)
        assertArrayEquals(garbage, main.readBytes())
        store.erase { }
        assertNotNull(store.update { it.copy(retentionHours = 6) })
        assertEquals(6, store.settingsNow().retentionHours)
    }

    /** On a full phone, or with a file that cannot be read at the moment. The data itself may be fine. */
    @Test fun aDatabaseThatDoesNotOpenIsNotCalledDamaged() = runBlocking {
        filled()
        main.setReadable(false)
        val store = box.store()
        assertNull(store.openRecords())
        assertEquals(StoreState.Unavailable(StoreProblem.NOT_NOW), store.state.value)
        main.setReadable(true)
        store.retry()
        assertEquals(1, store.openRecords()!!.dao.observations(Instant.EPOCH, 10).size)
    }

    @Test fun aChangeThatDoesNotFitStillApplies() = runBlocking {
        val store = box.store()
        val records = store.createRecords()!!
        records.limit(pages = 1)
        val names = List(3_000) { "Person $it" }
        assertNotNull(store.update { it.copy(retentionHours = 6, profile = it.profile.copy(vips = names)) })
        assertEquals("not on the disk", AppSettings(), SettingsCodec.decode(records.dao.settingsNow()))
        assertEquals(listOf(6, 6, 6), listOf(store.settingsNow(), store.settings.first(), records.settingsNow()).map { it.retentionHours })
        assertTrue(store.unsaved.first())
        // The next change starts from what the user sees.
        assertEquals(names, store.update { it.copy(retentionHours = 12) }!!.profile.vips)
        records.limit(pages = 1_000_000)
        store.write(store.currentGeneration) { it.settle(Instant.now(), ZoneOffset.UTC) }
        assertFalse(store.unsaved.first())
        assertEquals(12, box.store().settingsNow().retentionHours)
    }

    /** Nothing says what the lost change was. It may have been a pause. */
    @Test fun aLostChangeStopsCapture() = runBlocking {
        val now = Instant.now()
        fun CaptureSettings.allows(at: Instant) = windows().contains(at)
        val store = box.store()
        store.update { capturing(now) }
        assertTrue("saved settings are trusted", box.store().settingsNow().capture.running)

        // Other changes are lost as well, but they are no reason to stop.
        store.openRecords()!!.limit(pages = 1)
        store.update { it.copy(profile = it.profile.copy(vips = List(3_000) { n -> "Person $n" })) }
        assertTrue(store.unsaved.first())
        assertTrue("nothing about consent was lost", box.store().settingsNow().capture.running)

        store.update { it.copy(capture = it.capture.pause(now), profile = it.profile.copy(vips = List(3_000) { n -> "Person $n" })) }
        assertTrue(store.unsaved.first())
        // As after a restart: the memory of the first store is gone.
        val next = box.store()
        assertEquals(listOf(true, true, false), next.settingsNow().capture.let { listOf(it.lost, it.paused, it.running) })
        assertFalse("nothing from the lost pause may come in later", next.settingsNow().capture.start(now.plusSeconds(60)).allows(now.plusSeconds(30)))
        next.update { it.copy(capture = it.capture.start(now.plusSeconds(60))) }
        val last = box.store().settingsNow().capture
        assertTrue("the user decides again", last.running && !last.lost && last.allows(now.plusSeconds(61)))

        // Here a narrower scope is lost during a pause. Resuming must not bring the old one back without a word.
        next.update { it.copy(capture = it.capture.pause(now.plusSeconds(70))) }
        next.openRecords()!!.limit(pages = 1)
        next.update { it.copy(scope = Scope(ScopeMode.SELECTED, List(3_000) { n -> WorkspaceRule("Workspace $n") })) }
        assertTrue(next.unsaved.first())
        val after = box.store()
        assertTrue(after.settingsNow().capture.lost)

        // The phone is usually still full at that moment. Then "not saved, but it applies" would be wrong.
        after.openRecords()!!.limit(pages = 1)
        after.update { it.copy(profile = it.profile.copy(vips = List(3_000) { n -> "Person $n" })) }
        assertTrue(after.unsaved.first())
        val capture = CaptureController(box, after, CoroutineScope(Dispatchers.Default), Clock.systemUTC(), { ZoneOffset.UTC }) { _, _, _ -> }
        assertEquals(CaptureState.CHANGE_LOST, capture.state.first())
    }

    @Test fun erasingNeedsNoSpace() = runBlocking {
        filled()
        val store = box.store()
        checkNotNull(store.openRecords())
        // No file can be created here, not even the one that marks a started erase.
        box.noBackupFilesDir.deleteRecursively()
        store.erase { error("something refuses to stop") }
        assertEquals(StoreState.FirstRun, store.state.value)
        assertFalse(main.exists())
    }

    @Test fun eraseRemovesEveryFileAndRefusesLateWrites() = runBlocking {
        val store = filled()
        File(box.noBackupFilesDir, "models").mkdirs()
        File(box.noBackupFilesDir, "models/a.litertlm").writeText("weights")
        File(box.cacheDir, "leftover").writeText("cache")
        val old = store.currentGeneration
        val inside = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val running = async { store.write(old) { inside.complete(Unit); release.await(); it.ingest(dm("late one", now), ADAPTER, capturing(now), now) } }
        inside.await()
        val erasing = launch(kotlinx.coroutines.Dispatchers.Default) { store.erase { } }
        while (store.currentGeneration == old) kotlinx.coroutines.delay(5)
        val tooLate = async { store.write(old) { it.ingest(dm("too late", now), ADAPTER, capturing(now), now) } }
        release.complete(Unit)
        running.await()
        erasing.join()
        assertNull(tooLate.await())
        assertNull(store.update(old) { it.copy(retentionHours = 6) })
        assertEquals(StoreState.FirstRun, store.state.value)
        assertEquals(emptyList<File>(), box.files())
        assertNull(store.openRecords())
    }

    /** Once crashed the app: a screen opened a query in the moment the database closed. */
    @Test fun screensThatAreStillReadingSurviveAnErase() = runBlocking {
        val clock = TestClock()
        val store = box.store()
        repeat(12) { round ->
            val settings = capturing(clock.now)
            checkNotNull(store.update { settings })
            val reader = Reader(checkNotNull(store.openRecords()), flowOf(settings), clock) { ZoneOffset.UTC }
            val screens = List(4) {
                launch(Dispatchers.Default) {
                    while (isActive) {
                        withTimeoutOrNull(3) { reader.today.collect { } }
                        withTimeoutOrNull(3) { store.settings.collect { } }
                        reader.messages(listOf("any"), settings)
                        store.settingsNow()
                    }
                }
            }
            delay(20L + round)
            store.erase { }
            delay(20)
            screens.forEach { it.cancelAndJoin() }
        }
    }

    @Test fun anInterruptedEraseIsFinishedOnTheNextStart() = runBlocking {
        filled()
        File(box.noBackupFilesDir, "erase.pending").createNewFile()
        val store = box.store()
        assertNull(store.openRecords())
        assertEquals(StoreState.FirstRun, store.state.value)
        assertEquals(emptyList<File>(), box.files())
    }

    @get:Rule val migrations = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), BriefDatabase::class.java, emptyList(), Encrypted.factory(ByteArray(32) { 7 }))

    /** Builds an encrypted file from the exported first schema, fills it and lets the current code update it. */
    @Test fun aDatabaseFromTheFirstVersionKeepsItsData() = runBlocking {
        val name = "migration.db"
        migrations.createDatabase(name, 1).use {
            it.execSQL("INSERT INTO settings(id, json) VALUES(1, '{\"retentionHours\":48}')")
            it.execSQL("INSERT INTO conversation VALUES('c', 'ws:acme', 'slack', 'Acme', 0, 'DM', NULL, 'Mika')")
            it.execSQL("INSERT INTO observation VALUES(1, 'o', 'c', 'k', 'Mika', 0, 'Ada, please review #42', 0, 1000, 'MESSAGE', 5000, 1000, 1000, 'STABLE', NULL)")
            it.execSQL(
                "INSERT INTO item VALUES('i', 'c', 'Mika', 'REQUEST', 'P1', 'SELF', 'Ada, please review #42', NULL, NULL, 'RULES', NULL, NULL, NULL, NULL, 0, '[]', '[]', NULL, 1000, 2000, 1500)",
            )
            it.execSQL("INSERT INTO evidence VALUES('i', 'o', 'PRIMARY', 'Ada, please review #42', 0)")
            it.execSQL("INSERT INTO decision VALUES('i', 'DONE', 6000, NULL, NULL)")
        }
        migrations.runMigrationsAndValidate(name, 3, true, *BriefDatabase.MIGRATIONS).close()
        val db = androidx.room.Room.databaseBuilder(target, BriefDatabase::class.java, name)
            .openHelperFactory(Encrypted.factory(ByteArray(32) { 7 })).addMigrations(*BriefDatabase.MIGRATIONS).build()
        val dao = db.dao()
        assertEquals("{\"retentionHours\":48}", dao.settingsNow())
        val item = dao.itemsIn("ws:acme").single()
        assertEquals(listOf(2000L, 1500L, 2000L), listOf(item.lastAt, item.newsAt, item.arrivedAt).map { it.toEpochMilli() })
        assertEquals(io.github.arcbjorn.chuikanri.core.model.Status.DONE, dao.decision("i")?.status)
        assertNull(dao.observationsIn("ws:acme", java.time.Instant.EPOCH).single().withdrawnAt)
        db.close()
        target.deleteDatabase(name)
        Unit
    }
}
