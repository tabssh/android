package io.github.tabssh.storage.database

import android.app.Application
import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ConnectionSettingMigrationTest {
    private lateinit var helper: SupportSQLiteOpenHelper
    private lateinit var db: SupportSQLiteDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("connection_setting_migration_test.db")
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name("connection_setting_migration_test.db")
            .callback(object : SupportSQLiteOpenHelper.Callback(37) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE connections (" +
                            "id TEXT PRIMARY KEY NOT NULL, username TEXT NOT NULL, " +
                            "port INTEGER NOT NULL, connect_timeout INTEGER NOT NULL, " +
                            "compression INTEGER NOT NULL, theme TEXT NOT NULL, " +
                            "x11_forwarding INTEGER NOT NULL, agent_forwarding INTEGER NOT NULL)"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        helper = FrameworkSQLiteOpenHelperFactory().create(config)
        db = helper.writableDatabase
    }

    @After
    fun tearDown() {
        db.close()
        helper.close()
    }

    @Test
    fun legacyHistoricalDefaultsBecomeInheritedAndChangedValuesStayCustom() {
        db.execSQL(
            "INSERT INTO connections VALUES " +
                "('defaults', 'root', 22, 15, 1, 'dracula', 0, 0), " +
                "('custom', 'ops', 2200, 90, 0, 'nord', 1, 1)"
        )

        TabSSHDatabase.MIGRATION_37_38.migrate(db)

        db.query("SELECT id, setting_overrides FROM connections ORDER BY id").use { cursor ->
            cursor.moveToNext()
            assertEquals("custom", cursor.getString(0))
            assertEquals(
                "[\"username\",\"port\",\"connectTimeout\",\"compression\",\"theme\",\"x11Forwarding\",\"agentForwarding\"]",
                cursor.getString(1)
            )
            cursor.moveToNext()
            assertEquals("defaults", cursor.getString(0))
            assertEquals("[]", cursor.getString(1))
        }
    }
}
