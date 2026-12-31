package io.github.tabssh.storage.database.entities

import io.github.tabssh.storage.preferences.PreferenceManager

/** Current global values consumed by an SSH connection profile. */
data class ConnectionSettingDefaults(
    val username: String,
    val port: Int,
    val connectTimeout: Int,
    val compression: Boolean,
    val theme: String,
    val x11Forwarding: Boolean,
    val agentForwarding: Boolean
)

/** Resolves inherited profile fields against the live global settings. */
object ConnectionSettingsResolver {
    const val USERNAME = "username"
    const val PORT = "port"
    const val CONNECT_TIMEOUT = "connectTimeout"
    const val COMPRESSION = "compression"
    const val THEME = "theme"
    const val X11_FORWARDING = "x11Forwarding"
    const val AGENT_FORWARDING = "agentForwarding"

    private val keys = setOf(USERNAME, PORT, CONNECT_TIMEOUT, COMPRESSION, THEME, X11_FORWARDING, AGENT_FORWARDING)

    /** Keeps nullable boolean inheritance unless the user changed its control. */
    fun nullableBooleanAfterEdit(
        previous: Boolean?,
        changed: Boolean,
        entered: Boolean
    ): Boolean? = if (changed) entered else previous

    fun defaults(preferences: PreferenceManager): ConnectionSettingDefaults = ConnectionSettingDefaults(
        username = preferences.getDefaultUsername(),
        port = preferences.getDefaultPort(),
        connectTimeout = preferences.getConnectTimeout(),
        compression = preferences.isCompressionEnabled(),
        theme = preferences.getTheme(),
        x11Forwarding = preferences.isX11ForwardingDefault(),
        agentForwarding = preferences.isAgentForwardingDefault()
    )

    fun resolve(profile: ConnectionProfile, defaults: ConnectionSettingDefaults): ConnectionProfile {
        val custom = explicitOverrides(profile)
        return profile.copy(
            username = if (USERNAME in custom) profile.username else defaults.username,
            port = if (PORT in custom) profile.port else defaults.port,
            connectTimeout = if (CONNECT_TIMEOUT in custom) profile.connectTimeout else defaults.connectTimeout,
            compression = if (COMPRESSION in custom) profile.compression else defaults.compression,
            theme = if (THEME in custom) profile.theme else defaults.theme,
            x11Forwarding = if (X11_FORWARDING in custom) profile.x11Forwarding else defaults.x11Forwarding,
            agentForwarding = if (AGENT_FORWARDING in custom) profile.agentForwarding else defaults.agentForwarding
        )
    }

    /** Builds the persisted custom-state list from the editor's entered values. */
    fun overridesForSave(
        entered: ConnectionProfile,
        defaults: ConnectionSettingDefaults,
        previous: ConnectionProfile?
    ): List<String> {
        val prior = previous?.let(::explicitOverrides).orEmpty()
        return buildList {
            if (entered.username != defaults.username || (USERNAME in prior && previous?.username == entered.username)) add(USERNAME)
            if (entered.port != defaults.port || (PORT in prior && previous?.port == entered.port)) add(PORT)
            if (entered.connectTimeout != defaults.connectTimeout || (CONNECT_TIMEOUT in prior && previous?.connectTimeout == entered.connectTimeout)) add(CONNECT_TIMEOUT)
            if (entered.compression != defaults.compression || (COMPRESSION in prior && previous?.compression == entered.compression)) add(COMPRESSION)
            if (entered.theme != defaults.theme || (THEME in prior && previous?.theme == entered.theme)) add(THEME)
            if (entered.x11Forwarding != defaults.x11Forwarding || (X11_FORWARDING in prior && previous?.x11Forwarding == entered.x11Forwarding)) add(X11_FORWARDING)
            if (entered.agentForwarding != defaults.agentForwarding || (AGENT_FORWARDING in prior && previous?.agentForwarding == entered.agentForwarding)) add(AGENT_FORWARDING)
        }
    }

    /**
     * Legacy database rows and backup payloads lack state metadata. Values equal
     * to historical model defaults are classified as inherited during migration.
     */
    fun explicitOverrides(profile: ConnectionProfile): Set<String> = profile.settingOverrides
        ?.filter { it in keys }
        ?.toSet()
        ?: buildSet {
            if (profile.username != "root") add(USERNAME)
            if (profile.port != 22) add(PORT)
            if (profile.connectTimeout != 15) add(CONNECT_TIMEOUT)
            if (!profile.compression) add(COMPRESSION)
            if (profile.theme != "dracula") add(THEME)
            if (profile.x11Forwarding) add(X11_FORWARDING)
            if (profile.agentForwarding) add(AGENT_FORWARDING)
        }
}
