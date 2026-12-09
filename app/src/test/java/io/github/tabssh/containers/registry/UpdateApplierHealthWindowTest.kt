package io.github.tabssh.containers.registry

import android.app.Application
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UpdateApplierHealthWindowTest {

    private fun inspect(healthcheck: String?): JSONObject {
        val check = healthcheck?.let { ""","Healthcheck":$it""" }.orEmpty()
        return JSONObject("""{"Config":{"Image":"app"$check}}""")
    }

    @Test
    fun `no healthcheck keeps the default window`() {
        assertEquals(90_000L, UpdateApplier.healthWindowMs(inspect(null)))
    }

    @Test
    fun `docker default timing widens the window past the default`() {
        // 3 retries x (30s interval + 30s timeout) + the first 30s interval.
        assertEquals(210_000L, UpdateApplier.healthWindowMs(inspect("""{"Test":["CMD-SHELL","true"]}""")))
    }

    @Test
    fun `start period and retries are counted`() {
        val check = """{"Test":["CMD-SHELL","true"],"Interval":10000000000,"Timeout":5000000000,
            "StartPeriod":120000000000,"Retries":5}"""
        assertEquals(120_000L + 5 * 15_000L + 10_000L, UpdateApplier.healthWindowMs(inspect(check)))
    }

    @Test
    fun `a fast healthcheck never shortens the default window`() {
        val check = """{"Test":["CMD-SHELL","true"],"Interval":1000000000,"Timeout":1000000000,"Retries":1}"""
        assertEquals(90_000L, UpdateApplier.healthWindowMs(inspect(check)))
    }

    @Test
    fun `an extreme healthcheck is capped`() {
        val check = """{"Test":["CMD-SHELL","true"],"StartPeriod":86400000000000}"""
        assertEquals(15 * 60_000L, UpdateApplier.healthWindowMs(inspect(check)))
    }
}
