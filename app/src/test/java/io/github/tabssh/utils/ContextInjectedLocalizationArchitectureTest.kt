package io.github.tabssh.utils

import java.io.File
import kotlin.test.assertTrue
import org.junit.Test

class ContextInjectedLocalizationArchitectureTest {

    @Test
    fun localizationAndApplicationServicesHaveNoStaticContextLookup() {
        val mainSources = File(appDir(), "src/main/java")
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
        val forbidden = Regex(
            """(?<![\w.])uiText\s*\(|TabSSHApplication\.(?:get|instanceOrNull)\s*\(|@Volatile\s+private\s+var\s+INSTANCE\s*:\s*TabSSHApplication"""
        )
        val matches = mainSources.flatMap { source ->
            forbidden.findAll(source.readText()).map { match -> "${source.name}:${match.value}" }
        }

        assertTrue(matches.isEmpty(), "Static localization or Application lookup remains: $matches")
    }

    private fun appDir(): File {
        var dir = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        repeat(6) {
            if (File(dir, "src/main/java").isDirectory && File(dir, "src/main/res/xml").isDirectory) return dir
            if (File(dir, "app/src/main/java").isDirectory) return File(dir, "app")
            dir = dir.parentFile ?: return@repeat
        }
        error("app module not found from ${System.getProperty("user.dir")}")
    }
}
