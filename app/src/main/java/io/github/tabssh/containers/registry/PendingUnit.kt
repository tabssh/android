package io.github.tabssh.containers.registry

import io.github.tabssh.storage.database.entities.ContainerAutoUpdatePolicy

/**
 * One thing the user updates on a host: a compose project with every pending container of it, or one
 * standalone container. [project] is null for a standalone container.
 */
data class PendingUnit(
    val name: String,
    val project: String?,
    val members: List<ContainerAutoUpdatePolicy>
) {
    companion object {
        /** The units of one host's pending updates, sorted by the name shown for each. */
        fun of(pending: List<ContainerAutoUpdatePolicy>): List<PendingUnit> = pending
            .groupBy { it.composeProject to if (it.composeProject == null) it.containerNameOrStackName else null }
            .map { (key, members) ->
                val (project, container) = key
                PendingUnit(project ?: container.orEmpty(), project, members.sortedBy { it.containerNameOrStackName })
            }
            .sortedBy { it.name.lowercase() }
    }
}
