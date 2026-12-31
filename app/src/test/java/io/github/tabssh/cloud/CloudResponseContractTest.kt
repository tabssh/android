package io.github.tabssh.cloud

import io.github.tabssh.testUiTextResolver
import java.io.File
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudResponseContractTest {

    @Test
    fun `valid empty collection remains a successful empty result`() {
        assertEquals("[]", requireCloudArray(JSONObject("{\"servers\":[]}"), "servers", testUiTextResolver).toString())
    }

    @Test
    fun `missing provider collection is an error instead of an empty result`() {
        assertThrows(IOException::class.java) {
            requireCloudArray(JSONObject("{\"message\":\"temporary provider failure\"}"), "servers", testUiTextResolver)
        }
    }

    @Test
    fun `empty UpCloud collection is accepted but missing wrapped collection fails`() {
        assertEquals(
            "[]",
            requireCloudNestedArray(JSONObject("{\"servers\":{\"server\":[]}}"), "servers", "server", testUiTextResolver).toString()
        )
        assertThrows(IOException::class.java) {
            requireCloudNestedArray(JSONObject("{\"servers\":{}}"), "servers", "server", testUiTextResolver)
        }
    }

    @Test
    fun `provider instance identifiers remain a single encoded path segment`() {
        val url = cloudActionUrl(
            "https://api.example.test",
            "v1",
            "instances",
            "resource/group?state=off",
            "restart"
        )
        assertEquals("/v1/instances/resource%2Fgroup%3Fstate=off/restart", url.encodedPath)
        assertEquals(null, url.query)
    }

    @Test
    fun `cloud pagination stays on the same HTTPS provider origin`() {
        assertEquals(
            "https://api.example.test/v2/servers?page=2",
            cloudPaginationUrl("https://api.example.test/v2/servers?page=1", "?page=2", testUiTextResolver)
        )
        assertThrows(IOException::class.java) {
            cloudPaginationUrl("https://api.example.test/v2/servers", "https://attacker.example/steal", testUiTextResolver)
        }
        assertThrows(IOException::class.java) {
            cloudPaginationUrl("https://api.example.test/v2/servers", "http://api.example.test/v2/servers", testUiTextResolver)
        }
    }

    @Test
    fun `cloud manager provides an explicit retry for a failed live listing`() {
        val path = "app/src/main/java/io/github/tabssh/ui/activities/CloudAccountManagerActivity.kt"
        val source = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
            ?.readText() ?: error("$path not found from ${File(".").absoluteFile}")
        assertTrue(source.contains("binding.buttonRetry.setOnClickListener"))
        assertTrue(source.contains("binding.layoutErrorState.visibility = View.VISIBLE"))
        assertTrue(source.contains("showActionRetry(getString(R.string.cloud_manager_toast_action_failed"))
        assertTrue(source.contains(".setPositiveButton(R.string.retry)"))
    }

    @Test
    fun `cloud power actions reject duplicate submissions and show progress`() {
        val path = "app/src/main/java/io/github/tabssh/ui/activities/CloudAccountManagerActivity.kt"
        val source = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
            ?.readText() ?: error("$path not found from ${File(".").absoluteFile}")
        val powerAction = source.substringAfter("private fun performPowerAction(")
            .substringBefore("private fun handleRestart(")
        val restartAction = source.substringAfter("private fun performRestartAction(")
            .substringBefore("private fun showActionRetry(")

        assertTrue(powerAction.contains("if (cloudActionInFlight) return"))
        assertTrue(powerAction.contains("cloudActionInFlight = true"))
        assertTrue(powerAction.contains("binding.progressLoading.visibility = View.VISIBLE"))
        assertTrue(powerAction.contains("cloudActionInFlight = false"))
        assertTrue(restartAction.contains("if (cloudActionInFlight) return"))
        assertTrue(restartAction.contains("cloudActionInFlight = true"))
        assertTrue(restartAction.contains("binding.progressLoading.visibility = View.VISIBLE"))
        assertTrue(restartAction.contains("cloudActionInFlight = false"))
    }

    @Test
    fun `successful actions queue refresh after an active inventory load`() {
        val path = "app/src/main/java/io/github/tabssh/ui/activities/CloudAccountManagerActivity.kt"
        val source = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
            ?.readText() ?: error("$path not found from ${File(".").absoluteFile}")
        assertTrue(source.contains("queuedRefreshAccount = acct"))
        assertTrue(source.contains("activeLoad?.join()"))
        assertTrue(source.contains("loadInstances(queuedAccount)"))
    }

    @Test
    fun `cloud manager uses Snackbar feedback instead of Toast`() {
        val path = "app/src/main/java/io/github/tabssh/ui/activities/CloudAccountManagerActivity.kt"
        val source = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
            ?.readText() ?: error("$path not found from ${File(".").absoluteFile}")

        assertTrue(source.contains("Snackbar.make(findViewById(android.R.id.content), message, Snackbar.LENGTH_SHORT)"))
        assertTrue(source.contains("showErrorSnackbar(message = getString(R.string.cloud_manager_toast_token_invalid))"))
        assertTrue(source.contains("showSetupErrorAndFinish(getString(R.string.cloud_manager_toast_account_not_found))"))
        assertFalse(source.contains("Toast.makeText"))
        assertFalse(source.contains("import android.widget.Toast"))
    }

    @Test
    fun `cloud manager renders live provider data from the Room cache`() {
        val path = "app/src/main/java/io/github/tabssh/ui/activities/CloudAccountManagerActivity.kt"
        val source = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
            ?.readText() ?: error("$path not found from ${File(".").absoluteFile}")

        assertTrue(source.contains("snapshots.getForAccount(acct.id).map { it.toCloudInstanceState() }"))
        assertTrue(source.contains("snapshots.replaceForAccount(acct.id, fetched.mapIndexed { index, instance -> instance.toSnapshot(acct.id, position = index) })"))
        assertTrue(source.contains("screen.showFailure(message, cached)"))
        assertTrue(source.contains("onCachedLoadFailure = { message ->"))
        assertFalse(source.contains("adapter.submitList(fetched)"))
    }
}
