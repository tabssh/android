package io.github.tabssh.storage.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DatabaseBaselineTest {

    @Test
    fun freshDatabaseUsesVersionOneAndCurrentEntitySchema() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val database = Room.inMemoryDatabaseBuilder(context, TabSSHDatabase::class.java).build()

        try {
            val room = database
            val sqlite = room.openHelper.writableDatabase
            sqlite.query("PRAGMA user_version").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }

            val expectedTables = setOf(
                "connections",
                "identities",
                "network_routes",
                "domains",
                "vps_hosts",
                "sync_tombstones",
                "sync_shadow"
            )
            val actualTables = mutableSetOf<String>()
            sqlite.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
                while (cursor.moveToNext()) actualTables.add(cursor.getString(0))
            }
            assertTrue(actualTables.containsAll(expectedTables))
        } finally {
            database.close()
        }
    }
}
