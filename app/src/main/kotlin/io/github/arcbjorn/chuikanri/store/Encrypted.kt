package io.github.arcbjorn.chuikanri.store

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

object Encrypted {
    init {
        System.loadLibrary("sqlcipher")
    }

    fun open(context: Context, key: ByteArray): BriefDatabase =
        Room.databaseBuilder(context, BriefDatabase::class.java, BriefDatabase.FILE)
            .openHelperFactory(factory(key))
            .addMigrations(*BriefDatabase.MIGRATIONS)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()

    fun factory(key: ByteArray): SupportSQLiteOpenHelper.Factory {
        // The key is already random, so it is passed as raw bytes and skips password stretching.
        val raw = "x'${key.joinToString("") { "%02x".format(it) }}'".toByteArray(Charsets.US_ASCII)
        val hook = object : SQLiteDatabaseHook {
            override fun preKey(connection: SQLiteConnection) = Unit
            override fun postKey(connection: SQLiteConnection) {
                // This one answers with its new value, which execute() treats as an error.
                connection.executeForString("PRAGMA secure_delete = ON", emptyArray(), null)
                connection.execute("PRAGMA temp_store = MEMORY", emptyArray(), null)
            }
        }
        return KeepOnCorruption(SupportOpenHelperFactory(raw, hook, true))
    }

    /**
     * AndroidX and SQLCipher both delete the database file when it looks corrupt, and a wrong key looks
     * exactly like that. Deleting is the user's decision, so this only reports the problem.
     */
    private class KeepOnCorruption(private val inner: SupportSQLiteOpenHelper.Factory) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
            val real = configuration.callback
            val guarded = object : SupportSQLiteOpenHelper.Callback(real.version) {
                override fun onConfigure(db: SupportSQLiteDatabase) = real.onConfigure(db)
                override fun onCreate(db: SupportSQLiteDatabase) = real.onCreate(db)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = real.onUpgrade(db, oldVersion, newVersion)
                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = real.onDowngrade(db, oldVersion, newVersion)
                override fun onOpen(db: SupportSQLiteDatabase) = real.onOpen(db)
                override fun onCorruption(db: SupportSQLiteDatabase) = Unit
            }
            return inner.create(
                SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
                    .name(configuration.name)
                    .callback(guarded)
                    .noBackupDirectory(configuration.useNoBackupDirectory)
                    .allowDataLossOnRecovery(false)
                    .build(),
            )
        }
    }

    fun files(context: Context): List<File> {
        val main = context.getDatabasePath(BriefDatabase.FILE)
        return listOf("", "-wal", "-shm", "-journal").map { File(main.path + it) }
    }
}
