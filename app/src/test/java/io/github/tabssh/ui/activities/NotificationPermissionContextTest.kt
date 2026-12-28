package io.github.tabssh.ui.activities

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class NotificationPermissionContextTest {
    private fun projectFile(path: String): File = listOf(File(path), File("../$path")).firstOrNull { it.isFile }
        ?: error("$path not found from ${File(".").absoluteFile}")

    @Test
    fun backgroundConnectionServicesUseTheDataSyncForegroundType() {
        val parserFactory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val manifest = parserFactory
            .newDocumentBuilder()
            .parse(projectFile("app/src/main/AndroidManifest.xml"))
        val androidNamespace = "http://schemas.android.com/apk/res/android"
        val serviceNames = setOf(
            ".services.SSHConnectionService",
            ".services.VncKeepAliveService"
        )
        val serviceTypes = (0 until manifest.getElementsByTagName("service").length)
            .map { manifest.getElementsByTagName("service").item(it) as Element }
            .filter { it.getAttributeNS(androidNamespace, "name") in serviceNames }
            .associate {
                it.getAttributeNS(androidNamespace, "name") to
                    it.getAttributeNS(androidNamespace, "foregroundServiceType")
            }
        assertEquals(serviceNames.associateWith { "dataSync" }, serviceTypes)

        val permissionNames = (0 until manifest.getElementsByTagName("uses-permission").length)
            .map { manifest.getElementsByTagName("uses-permission").item(it) as Element }
            .map { it.getAttributeNS(androidNamespace, "name") }
        assertTrue("android.permission.FOREGROUND_SERVICE_DATA_SYNC" in permissionNames)
        assertFalse(permissionNames.any { it.endsWith("FOREGROUND_SERVICE_SPECIAL_USE") })

        for (servicePath in listOf(
            "app/src/main/java/io/github/tabssh/services/SSHConnectionService.kt",
            "app/src/main/java/io/github/tabssh/services/VncKeepAliveService.kt"
        )) {
            val serviceSource = projectFile(servicePath).readText()
            assertTrue(serviceSource.contains("override fun onTimeout(startId: Int, fgsType: Int)"))
            assertTrue(serviceSource.contains("stopSelf()"))
        }
    }

    @Test
    fun startupDoesNotRequestNotificationPermission() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/MainActivity.kt").readText()
        assertFalse(source.contains("POST_NOTIFICATIONS"))
        assertFalse(source.contains("requestNotificationPermission"))
    }

    @Test
    fun enablingNotificationsRequestsPermissionFromItsSettingsAction() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/SettingsActivity.kt").readText()
        val listener = source.substringAfter("findPreference<SwitchPreferenceCompat>(\"notif.enabled\")")
            .substringBefore("// The F-Droid flavor")
        assertTrue(listener.contains("setOnPreferenceChangeListener"))
        assertTrue(listener.contains("requestNotificationPermissionInContext()"))
        assertTrue(listener.contains("isPersistent = false"))
        assertTrue(listener.contains("hasNotificationPermission()"))
        assertTrue(source.contains("shouldShowRequestPermissionRationale(permission)"))
        assertTrue(source.contains("openSystemNotificationSettings()"))
        assertFalse(source.contains("runtime_permission_state"))
    }

    @Test
    fun cameraPairingHandlesRationaleAndPermanentDenialBeforeLaunchingScanner() {
        val source = projectFile("app/src/main/java/io/github/tabssh/ui/activities/ImportFromQrActivity.kt").readText()
        val permissionFlow = source.substringAfter("private fun ensureCameraPermissionThenScan()")
            .substringBefore("private fun openCameraPermissionSettings()")
        assertTrue(permissionFlow.contains("PermissionRequestPolicy.action"))
        assertTrue(permissionFlow.contains("shouldShowRequestPermissionRationale"))
        assertTrue(permissionFlow.contains("wasPairingCameraPermissionRequested"))
        assertTrue(permissionFlow.contains("openCameraPermissionSettings()"))
    }

    @Test
    fun activeAndConnectingSessionNotificationsHaveDirectActions() {
        val source = projectFile("app/src/main/java/io/github/tabssh/utils/NotificationHelper.kt").readText()
        val sessionBuilder = source.substringAfter("fun buildTabStatusNotification(")
            .substringBefore("fun buildGraphicalTabStatusNotification(")
        val graphicalBuilder = source.substringAfter("fun buildGraphicalTabStatusNotification(")
            .substringBefore("private fun buildDisconnectPendingIntent(")
        assertTrue(sessionBuilder.contains("ConnectionState.CONNECTING"))
        assertTrue(sessionBuilder.contains("buildDisconnectPendingIntent(context, tabId)"))
        assertTrue(graphicalBuilder.contains("ConnectionState.CONNECTING"))
        assertTrue(graphicalBuilder.contains("buildDisconnectPendingIntent(context, tabId)"))
        assertTrue(source.contains("buildDisconnectAllPendingIntent(context)"))
    }

    @Test
    fun transientSshAnchorOffersAConfirmedServiceStop() {
        val service = projectFile("app/src/main/java/io/github/tabssh/services/SSHConnectionService.kt").readText()
        val confirmation = projectFile("app/src/main/java/io/github/tabssh/ui/activities/ConfirmSshServiceStopActivity.kt").readText()
        assertTrue(service.contains("ConfirmSshServiceStopActivity::class.java"))
        assertTrue(service.contains("notif_action_stop_background_service"))
        assertTrue(confirmation.contains("SSHConnectionService.stopService(this)"))
        assertTrue(confirmation.contains("ssh_service_stop_message"))
    }
}
