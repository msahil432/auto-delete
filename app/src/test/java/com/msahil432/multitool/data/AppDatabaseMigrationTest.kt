package com.msahil432.multitool.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Upgrade test for the 3 -> 4 migration (spec 27 section 4.8).
 *
 * Builds a version-4 database, rewinds it to version 3 by dropping `wallpaper_items`, inserts a
 * row in an existing table, then opens it with the same migrations the app uses. The test checks
 * that the row survives and the new table appears. No destructive fallback is configured, so a
 * missing migration makes the test fail instead of wiping data.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppDatabaseMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun migrated(name: String) = Room.databaseBuilder(context, AppDatabase::class.java, name)
        .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
        .allowMainThreadQueries()
        .build()

    @Test
    fun upgradeFromVersion3_keepsExistingRowsAndCreatesWallpaperTable() {
        val name = "migration_3_4_test.db"
        val path = context.getDatabasePath(name).absolutePath
        context.getDatabasePath(name).parentFile?.mkdirs()

        // 1. Create a fresh version-4 database with Room's generated schema.
        migrated(name).also { it.openHelper.writableDatabase; it.close() }

        // 2. Rewind it to version 3: drop the new table, add a row to an existing table, set user_version.
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL("DROP TABLE wallpaper_items")
            raw.execSQL(
                "INSERT INTO downloads (sourcePageUrl, mediaUrl, fileName, mediaType, status, progressPercent, " +
                    "totalBytes, downloadedBytes, transcodeStatus, originalSizeBytes, compressedSizeBytes, createdAt, updatedAt) " +
                    "VALUES ('https://example.test/page', 'https://example.test/v.mp4', 'v.mp4', 'VIDEO', 'QUEUED', 0, " +
                    "-1, 0, 'NOT_APPLICABLE', -1, -1, 1, 1)"
            )
            raw.execSQL("PRAGMA user_version = 3")
        }

        // 3. Open with the app's migrations and check the result.
        val upgraded = migrated(name)
        val db = upgraded.openHelper.readableDatabase
        assertEquals(4, db.version)
        db.query("SELECT COUNT(*) FROM downloads").use { c ->
            c.moveToFirst()
            assertEquals("existing download row must survive the upgrade", 1, c.getInt(0))
        }
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='wallpaper_items'").use { c ->
            assertTrue("wallpaper_items must exist after upgrade", c.moveToFirst())
        }
        upgraded.close()
        context.deleteDatabase(name)
    }
}
