package io.github.tabssh.sftp

import java.util.concurrent.ConcurrentHashMap

/** Process-wide lookup for transfer tasks so notification actions can cancel the active operation. */
internal object TransferTaskRegistry {
    private val tasks = ConcurrentHashMap<String, TransferTask>()

    fun register(task: TransferTask) {
        tasks[task.id] = task
    }

    fun unregister(task: TransferTask) {
        tasks.remove(task.id, task)
    }

    fun cancel(id: String): Boolean {
        val task = tasks[id] ?: return false
        task.cancel()
        return true
    }
}
