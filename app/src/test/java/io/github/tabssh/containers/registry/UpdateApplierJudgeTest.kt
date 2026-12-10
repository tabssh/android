package io.github.tabssh.containers.registry

import android.app.Application
import io.github.tabssh.containers.registry.UpdateApplier.Judgement
import io.github.tabssh.containers.runconfig.RecreateContainer
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UpdateApplierJudgeTest {

    private fun inspect(
        running: Boolean = true,
        health: String? = null,
        restarting: Boolean = false,
        restartCount: Int = 0
    ): JSONObject {
        val healthBlock = health?.let { ""","Health":{"Status":"$it"}""" }.orEmpty()
        return JSONObject(
            """{"RestartCount":$restartCount,"State":{"Running":$running,"Restarting":$restarting$healthBlock}}"""
        )
    }

    private val uptime = RecreateContainer.VERIFY_WINDOW_MS
    private val limit = UpdateApplier.VERIFY_LIMIT_MS

    @Test
    fun `the whole watch is at most a minute`() {
        assertTrue(limit <= 60_000L)
        assertTrue(uptime <= limit)
    }

    @Test
    fun `a healthy container passes at once`() {
        assertEquals(Judgement.PASS_HEALTHY, UpdateApplier.judge(inspect(health = "healthy"), 3_000))
    }

    @Test
    fun `an unhealthy container fails at once`() {
        assertEquals(Judgement.FAIL_UNHEALTHY, UpdateApplier.judge(inspect(health = "unhealthy"), 3_000))
    }

    @Test
    fun `a starting healthcheck waits, then is accepted when the container has stayed up for the limit`() {
        assertEquals(Judgement.WAIT, UpdateApplier.judge(inspect(health = "starting"), limit - 1))
        assertEquals(Judgement.PASS_HEALTH_PENDING, UpdateApplier.judge(inspect(health = "starting"), limit))
    }

    @Test
    fun `an image without a healthcheck is judged by uptime alone`() {
        assertEquals(Judgement.WAIT, UpdateApplier.judge(inspect(), uptime - 1))
        assertEquals(Judgement.PASS_UPTIME, UpdateApplier.judge(inspect(), uptime))
        assertEquals(Judgement.PASS_UPTIME, UpdateApplier.judge(inspect(health = "none"), uptime))
    }

    @Test
    fun `a container that is not running fails whatever its health says`() {
        assertEquals(Judgement.FAIL_NOT_RUNNING, UpdateApplier.judge(inspect(running = false, health = "healthy"), 3_000))
        assertEquals(Judgement.FAIL_NOT_RUNNING, UpdateApplier.judge(JSONObject("{}"), 3_000))
    }

    @Test
    fun `a container that restarts fails even while it looks healthy`() {
        assertEquals(Judgement.FAIL_RESTARTING, UpdateApplier.judge(inspect(restarting = true), 3_000))
        assertEquals(Judgement.FAIL_RESTARTING, UpdateApplier.judge(inspect(health = "healthy", restartCount = 2), 3_000))
    }
}
