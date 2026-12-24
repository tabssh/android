package io.github.tabssh.containers.registry

import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy
import kotlin.test.assertEquals
import org.junit.Test

class PendingUnitTest {

    private fun policy(name: String, project: String?) = ContainerAutoUpdatePolicy(
        containerHostId = 1,
        containerNameOrStackName = name,
        scope = if (project == null) "container" else "stack_service",
        composeProject = project
    )

    @Test
    fun aStackIsOneUnitAndStandaloneContainersStayApart() {
        val units = PendingUnit.of(
            listOf(policy("kasm_db", "kasm"), policy("proxy", null), policy("kasm_api", "kasm"), policy("agent", null))
        )
        assertEquals(listOf("agent", "kasm", "proxy"), units.map { it.name })
        assertEquals(listOf("kasm_api", "kasm_db"), units[1].members.map { it.containerNameOrStackName })
    }

    @Test
    fun aContainerNamedLikeAStackIsNotMergedIntoIt() {
        val units = PendingUnit.of(listOf(policy("web", null), policy("web_app", "web")))
        assertEquals(2, units.size)
    }
}
