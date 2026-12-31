package io.github.tabssh.cloud

import io.github.tabssh.R
import io.github.tabssh.storage.database.entities.ConnectionProfile
import io.github.tabssh.utils.UiTextResolver
import io.github.tabssh.utils.uiText
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Wave 5.1 — Cloud provider abstraction.
 *
 * Each provider (DigitalOcean, Hetzner, Linode, …) implements this single
 * `fetchInventory` method against its public REST API. The provider returns
 * a list of import candidates which the UI shows for confirmation; we don't
 * silently mutate the connections table behind the user's back.
 *
 * IPv4 / IPv6 handling: prefer the public IPv4 address when available; fall
 * back to v6 if the host has no v4 (a more common scenario as v4 exhaustion
 * grows). Hosts with no public address are skipped.
 */
interface CloudProvider {

    val type: CloudProviderType

    /**
     * Pull the live inventory using [bearerToken]. Throws on auth/network
     * failure — caller catches and reports to the user.
     */
    suspend fun fetchInventory(bearerToken: String, accountName: String): List<ImportCandidate>

    /**
     * Fetch live instance states with power status, IP, and region info.
     * Returns all instances regardless of state.
     */
    suspend fun fetchLiveInstances(bearerToken: String): List<CloudInstanceState>

    /** Start a stopped instance. Returns true if the request was accepted. */
    suspend fun startInstance(bearerToken: String, instanceId: String): Boolean

    /** Stop a running instance (graceful). Returns true if the request was accepted. */
    suspend fun stopInstance(bearerToken: String, instanceId: String): Boolean

    /** Restart a running instance (graceful reboot). Returns true if accepted. */
    suspend fun restartInstance(bearerToken: String, instanceId: String): Boolean

    /** Force restart a running instance (hard power cycle). Returns true if accepted. */
    suspend fun forceRestartInstance(bearerToken: String, instanceId: String): Boolean
}

/**
 * Tagged enum of supported providers. The string `tag` matches the
 * `cloud_accounts.provider` column.
 */
enum class CloudProviderType(val tag: String, val displayName: String, private val helpRes: Int?, private val helpFormat: String = "") {
    DIGITALOCEAN("digitalocean", "DigitalOcean", R.string.err_cloud_help_bearer),
    HETZNER("hetzner", "Hetzner Cloud", R.string.err_cloud_help_bearer),
    LINODE("linode", "Linode (Akamai)", R.string.err_cloud_help_pat),
    VULTR("vultr", "Vultr", R.string.err_cloud_help_api_key),
    AWS("aws", "AWS EC2", R.string.err_cloud_help_aws),
    GCP("gcp", "GCP Compute Engine", R.string.err_cloud_help_gcp),
    AZURE("azure", "Azure VMs", null, "TENANT:CLIENT_ID:CLIENT_SECRET:SUBSCRIPTION_ID"),
    OCI("oci", "Oracle Cloud (OCI)", R.string.err_cloud_help_oci),
    SCALEWAY("scaleway", "Scaleway", R.string.err_cloud_help_scaleway),
    UPCLOUD("upcloud", "UpCloud", null, "api_username:api_password"),
    HOSTINGER("hostinger", "Hostinger", R.string.err_cloud_help_bearer);

    /** The credential hint; a bare credential layout is shown as written in every language. */
    fun tokenHelp(resolver: UiTextResolver): String = helpRes?.let { resolver.uiText(it) } ?: helpFormat

    companion object {
        fun fromTag(tag: String): CloudProviderType? = entries.firstOrNull { it.tag == tag }
    }
}

/**
 * One pre-mapped import candidate: a [ConnectionProfile] proposal plus a
 * description / source tag. The UI shows these in a multi-select dialog
 * so the user can pick which to actually persist.
 */
data class ImportCandidate(
    val profile: ConnectionProfile,
    // e.g. "DigitalOcean / nyc3"
    val sourceLabel: String,
    // non-null = candidate skipped, with reason
    val skipped: String? = null
)

/**
 * Factory extension: create the appropriate [CloudProvider] implementation
 * for each [CloudProviderType] value.
 */
fun CloudProviderType.newClient(resolver: UiTextResolver): CloudProvider = when (this) {
    CloudProviderType.DIGITALOCEAN -> DigitalOceanClient(resolver)
    CloudProviderType.HETZNER -> HetznerClient(resolver)
    CloudProviderType.LINODE -> LinodeClient(resolver)
    CloudProviderType.VULTR -> VultrClient(resolver)
    CloudProviderType.AWS -> AwsEc2Client(resolver)
    CloudProviderType.GCP -> GcpComputeClient(resolver)
    CloudProviderType.AZURE -> AzureVmClient(resolver)
    CloudProviderType.OCI -> OciCloudClient(resolver)
    CloudProviderType.SCALEWAY -> ScalewayClient(resolver)
    CloudProviderType.UPCLOUD -> UpCloudClient(resolver)
    CloudProviderType.HOSTINGER -> HostingerClient(resolver)
}

/**
 * Typed cloud-API failure surfaced to the UI so it can distinguish between
 * "the user's stored token is bad — re-add the account" (401/403) and
 * "transient server / network error — try again" (5xx, timeouts, parse).
 *
 * The cloud clients raise [CloudAuthException] only on HTTP 401/403 from the
 * provider. Other failures remain typed exceptions for callers to map to
 * localized retry feedback without exposing raw provider messages.
 */
class CloudAuthException(message: String) : RuntimeException(message)

/**
 * Read a bounded provider response. Inventory and action endpoints are remote
 * input; an unexpectedly large/misbehaving response must not be buffered
 * without limit on the Android heap.
 */
internal fun readCloudResponseBody(body: ResponseBody?, resolver: UiTextResolver): String {
    body ?: return ""
    if (body.contentLength() > MAX_CLOUD_RESPONSE_BYTES) {
        throw IOException(resolver.uiText(R.string.err_cloud_too_large))
    }
    val source = body.source()
    source.request(MAX_CLOUD_RESPONSE_BYTES + 1L)
    if (source.buffer.size > MAX_CLOUD_RESPONSE_BYTES) {
        throw IOException(resolver.uiText(R.string.err_cloud_too_large))
    }
    return source.readByteString().utf8()
}

/** Reject a malformed provider collection response instead of rendering it as an empty account. */
internal fun requireCloudArray(root: JSONObject, fieldName: String, resolver: UiTextResolver): JSONArray = root.optJSONArray(fieldName) ?: throw IOException(resolver.uiText(R.string.err_cloud_invalid_response))

/** Require a provider's object-wrapped collection without mistaking failure for zero results. */
internal fun requireCloudNestedArray(root: JSONObject, objectName: String, fieldName: String, resolver: UiTextResolver): JSONArray = root.optJSONObject(objectName)?.let { requireCloudArray(it, fieldName, resolver) }
    ?: throw IOException(resolver.uiText(R.string.err_cloud_invalid_response))

/** Keep bearer-authenticated pagination on the original HTTPS provider origin. */
internal fun cloudPaginationUrl(currentUrl: String, candidate: String, resolver: UiTextResolver): String {
    val current = currentUrl.toHttpUrl()
    val next = current.resolve(candidate)
        ?: throw IOException(resolver.uiText(R.string.err_cloud_invalid_response))
    if (current.scheme != "https" || next.scheme != current.scheme ||
        next.host != current.host || next.port != current.port ||
        next.username.isNotEmpty() || next.password.isNotEmpty()
    ) {
        throw IOException(resolver.uiText(R.string.err_cloud_invalid_response))
    }
    return next.toString()
}

/** Append each untrusted provider identifier as one encoded URL path segment. */
internal fun cloudActionUrl(baseUrl: String, vararg pathSegments: String): HttpUrl = baseUrl.toHttpUrl().newBuilder().apply {
    pathSegments.forEach(::addPathSegment)
}.build()

private const val MAX_CLOUD_RESPONSE_BYTES = 16L * 1024L * 1024L

/**
 * Build the `advancedSettings` JSON stored on an imported profile.
 *
 * Every value here comes from a provider API or from the user-supplied account
 * name, so it is built through [org.json.JSONObject] rather than string
 * interpolation — an instance name or region containing a quote or backslash
 * must not be able to break out of the JSON document.
 */
fun cloudAdvancedSettings(vararg pairs: Pair<String, String>): String {
    val obj = org.json.JSONObject()
    for ((k, v) in pairs) obj.put(k, v)
    return obj.toString()
}
