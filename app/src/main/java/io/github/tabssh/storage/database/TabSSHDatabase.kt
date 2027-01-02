package io.github.tabssh.storage.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.RoomDatabase.JournalMode
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.tabssh.storage.database.dao.AuditLogDao
import io.github.tabssh.storage.database.dao.CertificateDao
import io.github.tabssh.storage.database.dao.CloudAccountDao
import io.github.tabssh.storage.database.dao.CloudInstanceSnapshotDao
import io.github.tabssh.storage.database.dao.ComposeStackDao
import io.github.tabssh.storage.database.dao.ConnectableHostDao
import io.github.tabssh.storage.database.dao.ConnectionDao
import io.github.tabssh.storage.database.dao.ConnectionGroupDao
import io.github.tabssh.storage.database.dao.ContainerAutoUpdatePolicyDao
import io.github.tabssh.storage.database.dao.ContainerHostDao
import io.github.tabssh.storage.database.dao.DomainDao
import io.github.tabssh.storage.database.dao.HostKeyDao
import io.github.tabssh.storage.database.dao.HypervisorAccountDao
import io.github.tabssh.storage.database.dao.HypervisorDao
import io.github.tabssh.storage.database.dao.HypervisorInventorySnapshotDao
import io.github.tabssh.storage.database.dao.IdentityDao
import io.github.tabssh.storage.database.dao.KeyDao
import io.github.tabssh.storage.database.dao.MacroDao
import io.github.tabssh.storage.database.dao.MonitorSlotDao
import io.github.tabssh.storage.database.dao.NetworkRouteDao
import io.github.tabssh.storage.database.dao.PaneGroupDao
import io.github.tabssh.storage.database.dao.PasteRecordDao
import io.github.tabssh.storage.database.dao.PendingSyncConflictDao
import io.github.tabssh.storage.database.dao.PortForwardDao
import io.github.tabssh.storage.database.dao.RegistryCredentialDao
import io.github.tabssh.storage.database.dao.SingleContainerConfigDao
import io.github.tabssh.storage.database.dao.SnippetDao
import io.github.tabssh.storage.database.dao.SyncLogDao
import io.github.tabssh.storage.database.dao.SyncShadowDao
import io.github.tabssh.storage.database.dao.SyncStateDao
import io.github.tabssh.storage.database.dao.SyncTombstoneDao
import io.github.tabssh.storage.database.dao.TabSessionDao
import io.github.tabssh.storage.database.dao.TelnetHostDao
import io.github.tabssh.storage.database.dao.ThemeDao
import io.github.tabssh.storage.database.dao.VncHostDao
import io.github.tabssh.storage.database.dao.VncIdentityDao
import io.github.tabssh.storage.database.dao.VpsHostDao
import io.github.tabssh.storage.database.dao.WorkspaceDao
import io.github.tabssh.storage.database.entities.AuditLogEntry
import io.github.tabssh.storage.database.entities.CloudAccount
import io.github.tabssh.storage.database.entities.CloudInstanceSnapshot
import io.github.tabssh.storage.database.entities.ComposeStack
import io.github.tabssh.storage.database.entities.ConnectableHost
import io.github.tabssh.storage.database.entities.ConnectionGroup
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import io.github.tabssh.storage.database.entities.ContainerHost
import io.github.tabssh.storage.database.entities.Domain
import io.github.tabssh.storage.database.entities.HostKeyEntry
import io.github.tabssh.storage.database.entities.HypervisorAccount
import io.github.tabssh.storage.database.entities.HypervisorInventorySnapshot
import io.github.tabssh.storage.database.entities.HypervisorProfile
import io.github.tabssh.storage.database.entities.Identity
import io.github.tabssh.storage.database.entities.Macro
import io.github.tabssh.storage.database.entities.MonitorSlot
import io.github.tabssh.storage.database.entities.NetworkRoute
import io.github.tabssh.storage.database.entities.PaneGroup
import io.github.tabssh.storage.database.entities.PasteRecord
import io.github.tabssh.storage.database.entities.PendingSyncConflict
import io.github.tabssh.storage.database.entities.PortForward
import io.github.tabssh.storage.database.entities.RegistryCredential
import io.github.tabssh.storage.database.entities.SingleContainerConfig
import io.github.tabssh.storage.database.entities.Snippet
import io.github.tabssh.storage.database.entities.StoredKey
import io.github.tabssh.storage.database.entities.SyncLogEntry
import io.github.tabssh.storage.database.entities.SyncShadow
import io.github.tabssh.storage.database.entities.SyncState
import io.github.tabssh.storage.database.entities.SyncTombstone
import io.github.tabssh.storage.database.entities.TabSession
import io.github.tabssh.storage.database.entities.TelnetHost
import io.github.tabssh.storage.database.entities.ThemeDefinition
import io.github.tabssh.storage.database.entities.TrustedCertificate
import io.github.tabssh.storage.database.entities.VncHost
import io.github.tabssh.storage.database.entities.VncIdentity
import io.github.tabssh.storage.database.entities.VpsHost
import io.github.tabssh.storage.database.entities.Workspace
import io.github.tabssh.utils.logging.Logger

/**
 * Main Room database for TabSSH.
 *
 * The current schema version is the `version` value in the @Database annotation
 * below — it is deliberately not repeated here, where it would go stale.
 * The one-time hard reset establishes version 1 as the clean schema baseline.
 * While app_reset is active, schema changes move its reset cutoff; numbered
 * migrations resume only after the user declares a migration era.
 */
@Database(
    entities = [
        ConnectionProfile::class,
        StoredKey::class,
        HostKeyEntry::class,
        TabSession::class,
        ThemeDefinition::class,
        TrustedCertificate::class,
        SyncState::class,
        ConnectionGroup::class,
        Snippet::class,
        Identity::class,
        AuditLogEntry::class,
        HypervisorProfile::class,
        Workspace::class,
        CloudAccount::class,
        Macro::class,
        HypervisorAccount::class,
        MonitorSlot::class,
        VncHost::class,
        VncIdentity::class,
        SyncTombstone::class,
        SyncShadow::class,
        PortForward::class,
        ContainerHost::class,
        ComposeStack::class,
        SingleContainerConfig::class,
        ContainerAutoUpdatePolicy::class,
        RegistryCredential::class,
        NetworkRoute::class,
        PendingSyncConflict::class,
        SyncLogEntry::class,
        Domain::class,
        VpsHost::class,
        PaneGroup::class,
        ConnectableHost::class,
        TelnetHost::class,
        PasteRecord::class,
        CloudInstanceSnapshot::class,
        HypervisorInventorySnapshot::class
    ],
    version = 1,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class TabSSHDatabase : RoomDatabase() {

    abstract fun connectionDao(): ConnectionDao
    abstract fun keyDao(): KeyDao
    abstract fun hostKeyDao(): HostKeyDao
    abstract fun tabSessionDao(): TabSessionDao
    abstract fun themeDao(): ThemeDao
    abstract fun certificateDao(): CertificateDao
    abstract fun syncStateDao(): SyncStateDao
    abstract fun connectionGroupDao(): ConnectionGroupDao
    abstract fun snippetDao(): SnippetDao
    abstract fun identityDao(): IdentityDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun hypervisorDao(): HypervisorDao
    abstract fun workspaceDao(): WorkspaceDao
    abstract fun cloudAccountDao(): CloudAccountDao
    abstract fun cloudInstanceSnapshotDao(): CloudInstanceSnapshotDao
    abstract fun hypervisorInventorySnapshotDao(): HypervisorInventorySnapshotDao
    abstract fun macroDao(): MacroDao
    abstract fun hypervisorAccountDao(): io.github.tabssh.storage.database.dao.HypervisorAccountDao
    abstract fun monitorSlotDao(): MonitorSlotDao
    abstract fun vncHostDao(): VncHostDao
    abstract fun vncIdentityDao(): VncIdentityDao
    abstract fun syncTombstoneDao(): SyncTombstoneDao
    abstract fun syncShadowDao(): SyncShadowDao
    abstract fun portForwardDao(): PortForwardDao
    abstract fun containerHostDao(): ContainerHostDao
    abstract fun composeStackDao(): ComposeStackDao
    abstract fun singleContainerConfigDao(): SingleContainerConfigDao
    abstract fun containerAutoUpdatePolicyDao(): ContainerAutoUpdatePolicyDao
    abstract fun pasteRecordDao(): PasteRecordDao
    abstract fun registryCredentialDao(): RegistryCredentialDao
    abstract fun networkRouteDao(): NetworkRouteDao
    abstract fun pendingSyncConflictDao(): PendingSyncConflictDao
    abstract fun syncLogDao(): SyncLogDao
    abstract fun domainDao(): DomainDao
    abstract fun vpsHostDao(): VpsHostDao
    abstract fun paneGroupDao(): PaneGroupDao
    abstract fun connectableHostDao(): ConnectableHostDao
    abstract fun telnetHostDao(): TelnetHostDao

    companion object {
        @Volatile
        private var instance: TabSSHDatabase? = null

        const val DATABASE_NAME = "tabssh_database"

        fun getDatabase(context: Context): TabSSHDatabase = instance ?: synchronized(this) {
            val instance = Room.databaseBuilder(
                context.applicationContext,
                TabSSHDatabase::class.java,
                DATABASE_NAME
            )
                .addCallback(DatabaseCallback())
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
            this.instance = instance
            instance
        }

        private class DatabaseCallback : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                // Enable FK enforcement so CASCADE deletes on TabSession and AuditLogEntry
                // (declared via @ForeignKey) actually fire at the SQLite level.
                // Safe for existing rows — FK checks only run on new writes, not on reads.
                db.execSQL("PRAGMA foreign_keys = ON")
            }
        }

        // Requires explicit opt-in to prevent accidental wipes.
        // Call sites must pass confirmed = true after showing the user a
        // destructive-action confirmation dialog.
        suspend fun clearAllData(context: Context, confirmed: Boolean = false) {
            require(confirmed) { "clearAllData called without confirmation — pass confirmed = true" }
            val db = getDatabase(context)
            db.clearAllTables()
        }
    }

    suspend fun performMaintenance() {
        val cutoffTime = System.currentTimeMillis() - (30L * 24 * 60 * 60 * 1000)
        tabSessionDao().deleteOldInactiveSessions(cutoffTime)
        openHelper.writableDatabase.execSQL("VACUUM")
        Logger.d("TabSSHDatabase", "Database maintenance completed")
    }
}
