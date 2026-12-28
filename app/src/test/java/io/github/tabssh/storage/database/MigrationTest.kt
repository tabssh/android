package io.github.tabssh.storage.database

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.res.AssetManager
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Room migration tests for TabSSHDatabase.
 *
 * Coverage: focused row-preservation checks for older migrations plus the full
 * v3 → v37 chain, including Room-generated auto migrations.
 *
 * Each single-step test verifies that the migration SQL runs without
 * error and that Room's schema validator agrees the resulting DB
 * matches the declared entity snapshot. The chain test exercises both
 * migrations in sequence.
 *
 * Versions 1 and 2 never shipped to real users and have no schema JSON;
 * v3 is the effective baseline, so they are intentionally not covered here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MigrationTest {

    private val testDbName = "tabssh_migration_test"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        schemaInstrumentation(),
        TabSSHDatabase::class.java
    )

    // Room's helper reads the schema JSON from the instrumentation context's assets; a JVM run serves the committed
    // app/schemas files from disk through a stub context and keeps the real target context for the database files.
    private fun schemaInstrumentation(): Instrumentation {
        val schemas = listOf(File("schemas"), File("app/schemas")).first { it.isDirectory }
        val assets = mock<AssetManager> {
            on { open(any()) } doAnswer { FileInputStream(File(schemas, it.getArgument<String>(0))) }
        }
        val context = mock<Context> { on { getAssets() } doReturn assets }
        val real = InstrumentationRegistry.getInstrumentation()
        return mock<Instrumentation> {
            on { getContext() } doReturn context
            on { getTargetContext() } doReturn real.targetContext
        }
    }

    // -------------------------------------------------------------------------
    // v3 → v4: keep_alive_in_background column added to vnc_hosts
    // -------------------------------------------------------------------------

    @Test
    fun migrate3To4_columnAdded() {
        helper.createDatabase(testDbName, 3).close()
        val db = helper.runMigrationsAndValidate(
            testDbName,
            4,
            true,
            TabSSHDatabase.MIGRATION_3_4
        )
        db.use {
            val c = it.query("PRAGMA table_info(vnc_hosts)")
            val cols = mutableListOf<String>()
            c.use { while (c.moveToNext()) cols.add(c.getString(1)) }
            assertTrue(
                "keep_alive_in_background must exist in vnc_hosts after 3→4",
                "keep_alive_in_background" in cols
            )
        }
    }

    // -------------------------------------------------------------------------
    // v4 → v5: sync_tombstones and sync_shadow tables created (H6 soft-delete)
    // -------------------------------------------------------------------------

    @Test
    fun migrate4To5_syncTablesCreated() {
        helper.createDatabase(testDbName, 4).close()
        val db = helper.runMigrationsAndValidate(
            testDbName,
            5,
            true,
            TabSSHDatabase.MIGRATION_4_5
        )
        db.use {
            val tables = mutableListOf<String>()
            val c = it.query(
                "SELECT name FROM sqlite_master WHERE type='table' " +
                    "AND name IN ('sync_tombstones','sync_shadow')"
            )
            c.use { while (c.moveToNext()) tables.add(c.getString(0)) }
            assertTrue("sync_tombstones must exist after 4→5", "sync_tombstones" in tables)
            assertTrue("sync_shadow must exist after 4→5", "sync_shadow" in tables)
        }
    }

    // -------------------------------------------------------------------------
    // v5 → v6: tab_sessions rebuilt for VNC-tab-swipe integration —
    // connection_id becomes nullable, vnc_host_id + tab_kind added, and an
    // existing row survives the rebuild with tab_kind='SSH', vnc_host_id=NULL.
    // -------------------------------------------------------------------------

    @Test
    fun migrate5To6_tabSessionsRebuilt_rowPreserved() {
        helper.createDatabase(testDbName, 5).use { db ->
            db.execSQL(
                "INSERT INTO connections (id, name, host, port, username, " +
                    "protocol, auth_type, save_password, terminal_type, encoding, " +
                    "compression, keep_alive, x11_forwarding, mosh_mode, " +
                    "multiplexer_mode, port_knock_delay_ms, connect_timeout, " +
                    "read_timeout, theme, agent_forwarding, ip_mode, color_tag, " +
                    "sort_order, created_at, last_connected, connection_count, " +
                    "notif_sound_mode, notif_vibrate_mode, last_synced_at, " +
                    "sync_version, modified_at, sync_device_id) VALUES " +
                    "('conn1', 'test', 'host', 22, 'user', 'ssh', 'PASSWORD', " +
                    "0, 'xterm-256color', 'UTF-8', 1, 1, 0, 'auto', 'OFF', " +
                    "100, 15, 30, 'dracula', 0, 'auto', 0, 0, 0, 0, 0, 0, 0, " +
                    "0, 0, 0, '')"
            )
            db.execSQL(
                "INSERT INTO tab_sessions (session_id, tab_id, connection_id, " +
                    "title, is_active, terminal_content, cursor_row, cursor_col, " +
                    "scroll_position, working_directory, environment_vars, " +
                    "created_at, last_activity, session_state, terminal_rows, " +
                    "terminal_cols, font_size, connection_state, last_error, " +
                    "has_unread_output, unread_lines, tab_order) VALUES " +
                    "('sess1', 'tab1', 'conn1', 'Tab 1', 1, '', 0, 0, 0, '/', " +
                    "'{}', 0, 0, 'DISCONNECTED', 24, 80, 14.0, 'DISCONNECTED', " +
                    "NULL, 0, 0, 0)"
            )
        }
        val db = helper.runMigrationsAndValidate(
            testDbName,
            6,
            true,
            TabSSHDatabase.MIGRATION_5_6
        )
        db.use {
            val c = it.query("PRAGMA table_info(tab_sessions)")
            val cols = mutableListOf<String>()
            c.use { while (c.moveToNext()) cols.add(c.getString(1)) }
            assertTrue("vnc_host_id must exist in tab_sessions after 5→6", "vnc_host_id" in cols)
            assertTrue("tab_kind must exist in tab_sessions after 5→6", "tab_kind" in cols)

            val row = it.query(
                "SELECT tab_kind, connection_id, vnc_host_id FROM tab_sessions " +
                    "WHERE session_id = 'sess1'"
            )
            row.use { rc ->
                assertTrue("preserved row must survive the rebuild", rc.moveToFirst())
                assertTrue("existing row must default to tab_kind='SSH'", rc.getString(0) == "SSH")
                assertTrue("connection_id must be preserved", rc.getString(1) == "conn1")
                assertTrue("vnc_host_id must be NULL for a pre-migration SSH row", rc.isNull(2))
            }
        }
    }

    // -------------------------------------------------------------------------
    // v8 → v9: the five Docker-feature tables created
    // -------------------------------------------------------------------------

    @Test
    fun migrate8To9_dockerTablesCreated() {
        helper.createDatabase(testDbName, 8).close()
        val db = helper.runMigrationsAndValidate(
            testDbName,
            9,
            true,
            TabSSHDatabase.MIGRATION_8_9
        )
        db.use {
            val expected = listOf(
                "docker_hosts",
                "compose_stacks",
                "single_container_configs",
                "container_auto_update_policies",
                "registry_credentials"
            )
            val tables = mutableListOf<String>()
            val c = it.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name IN (" +
                    expected.joinToString(",") { t -> "'$t'" } + ")"
            )
            c.use { while (c.moveToNext()) tables.add(c.getString(0)) }
            for (table in expected) {
                assertTrue("$table must exist after 8→9", table in tables)
            }
        }
    }

    // -------------------------------------------------------------------------
    // v9 → v10: docker_hosts gains the six custom-endpoint columns
    // -------------------------------------------------------------------------

    @Test
    fun migrate9To10_customEndpointColumnsAdded() {
        helper.createDatabase(testDbName, 9).apply {
            execSQL(
                "INSERT INTO docker_hosts (name, linked_connection_id, socket_path, " +
                    "transport_mode, compose_invocation, compose_base_path, " +
                    "run_config_base_path, last_connected, created_at) VALUES " +
                    "('h1', 'conn1', '/var/run/docker.sock', 'auto', 'auto', " +
                    "'/srv/\$USER/tabssh/docker/compose', '/srv/\$USER/tabssh/docker/docker', 0, 0)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(
            testDbName,
            10,
            true,
            TabSSHDatabase.MIGRATION_9_10
        )
        db.use {
            val c = it.query(
                "SELECT custom_host, custom_port, custom_username, custom_auth_type, " +
                    "custom_key_id, custom_identity_id, name FROM docker_hosts WHERE name = 'h1'"
            )
            c.use { rc ->
                assertTrue("pre-migration row must survive", rc.moveToFirst())
                for (i in 0..5) {
                    assertTrue("custom column $i must default to NULL", rc.isNull(i))
                }
                assertTrue("name must be preserved", rc.getString(6) == "h1")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Full chain v3 → v37 — includes every manual and Room-generated migration.
    // -------------------------------------------------------------------------

    @Test
    fun migrateChain3ToCurrent() {
        helper.createDatabase(testDbName, 3).close()
        helper.runMigrationsAndValidate(
            testDbName, 37, true,
            TabSSHDatabase.MIGRATION_3_4,
            TabSSHDatabase.MIGRATION_4_5,
            TabSSHDatabase.MIGRATION_5_6,
            TabSSHDatabase.MIGRATION_6_7,
            TabSSHDatabase.MIGRATION_7_8,
            TabSSHDatabase.MIGRATION_8_9,
            TabSSHDatabase.MIGRATION_9_10,
            TabSSHDatabase.MIGRATION_10_11,
            TabSSHDatabase.MIGRATION_11_12,
            TabSSHDatabase.MIGRATION_12_13,
            TabSSHDatabase.MIGRATION_13_14,
            TabSSHDatabase.MIGRATION_14_15,
            TabSSHDatabase.MIGRATION_15_16,
            TabSSHDatabase.MIGRATION_16_17,
            TabSSHDatabase.MIGRATION_17_18,
            TabSSHDatabase.MIGRATION_18_19,
            TabSSHDatabase.MIGRATION_19_20,
            TabSSHDatabase.MIGRATION_20_21,
            TabSSHDatabase.MIGRATION_21_22,
            TabSSHDatabase.MIGRATION_22_23,
            TabSSHDatabase.MIGRATION_23_24,
            TabSSHDatabase.MIGRATION_24_25,
            TabSSHDatabase.MIGRATION_25_26,
            TabSSHDatabase.MIGRATION_26_27,
            TabSSHDatabase.MIGRATION_27_28,
            TabSSHDatabase.MIGRATION_28_29,
            TabSSHDatabase.MIGRATION_29_30,
            TabSSHDatabase.MIGRATION_30_31,
            TabSSHDatabase.MIGRATION_34_35,
            TabSSHDatabase.MIGRATION_35_36,
            TabSSHDatabase.MIGRATION_36_37
        ).close()
    }

    @Test
    fun migrate35To37_preservesCloudAndAddsHypervisorInventoryCaches() {
        helper.createDatabase(testDbName, 35).close()
        helper.runMigrationsAndValidate(
            testDbName,
            37,
            true,
            TabSSHDatabase.MIGRATION_35_36,
            TabSSHDatabase.MIGRATION_36_37
        ).use { db ->
            val cloudCursor = db.query("PRAGMA table_info(cloud_instance_snapshots)")
            val cloudColumns = mutableSetOf<String>()
            cloudCursor.use { while (it.moveToNext()) cloudColumns.add(it.getString(1)) }
            assertTrue(cloudColumns.containsAll(setOf("account_id", "instance_id", "status", "metadata_json", "updated_at", "position")))
            val inventoryCursor = db.query("PRAGMA table_info(hypervisor_inventory_snapshots)")
            val inventoryColumns = mutableSetOf<String>()
            inventoryCursor.use { while (it.moveToNext()) inventoryColumns.add(it.getString(1)) }
            assertTrue(inventoryColumns.containsAll(setOf("profile_id", "provider", "resource_id", "position", "payload_json", "updated_at")))
            val foreignKeys = db.query("PRAGMA foreign_key_list(hypervisor_inventory_snapshots)")
            foreignKeys.use {
                assertTrue(it.moveToFirst())
                assertTrue(it.getString(it.getColumnIndexOrThrow("table")) == "hypervisors")
                assertTrue(it.getString(it.getColumnIndexOrThrow("on_delete")) == "CASCADE")
            }
        }
    }
}
