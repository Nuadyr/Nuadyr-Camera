package io.github.nuadyr.theme.gradle

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Runs the plugin in real Gradle builds (GradleRunner / TestKit).
 *
 * The fixture projects apply stand-ins for the Android and Compose plugins registered under their real ids
 * (see the `fakes` package and src/test/resources), so nothing here needs an Android SDK or the network.
 *
 * Set NUADYR_TEST_GRADLE_VERSION (for example 8.9) to run the same tests against another Gradle version.
 */
class NuadyrThemePluginTest {

    @get:Rule
    val projectDir = TemporaryFolder()

    // ---- applying ---------------------------------------------------------------------------

    @Test
    fun appliesToAndroidLibrary_createsExtensionWithDefaults() {
        singleProject(
            """
            plugins {
                id 'com.android.library'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'nuadyr.theme'
            }
            """
        )

        val output = run("report").output

        assertEquals("true", value(output, "EXTENSION"))
        assertEquals("true", value(output, "ADD_DEPENDENCY"))
        assertTrue(
            "default coordinates should be io.github.nuadyr:nuadyr-theme:<version>, was ${value(output, "COORDINATES")}",
            DEFAULT_COORDINATES.matches(value(output, "COORDINATES"))
        )
    }

    @Test
    fun appliesToAndroidLibrary_addsThemeDependencyToImplementation() {
        singleProject(
            """
            plugins {
                id 'com.android.library'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'nuadyr.theme'
            }
            """
        )

        val dependencies = dependencies(run("report").output)

        assertEquals(1, dependencies.size)
        assertTrue("unexpected dependency ${dependencies.single()}", DEFAULT_COORDINATES.matches(dependencies.single()))
    }

    @Test
    fun appliesToAndroidApplication_addsThemeDependencyToImplementation() {
        singleProject(
            """
            plugins {
                id 'com.android.application'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'nuadyr.theme'
            }
            """
        )

        val dependencies = dependencies(run("report").output)

        assertEquals(1, dependencies.size)
        assertTrue("unexpected dependency ${dependencies.single()}", DEFAULT_COORDINATES.matches(dependencies.single()))
    }

    @Test
    fun pluginOrderDoesNotMatter_nuadyrAppliedBeforeAndroid() {
        singleProject(
            """
            plugins {
                id 'nuadyr.theme'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'com.android.library'
            }
            """
        )

        val dependencies = dependencies(run("report").output)

        assertEquals(1, dependencies.size)
        assertTrue("unexpected dependency ${dependencies.single()}", DEFAULT_COORDINATES.matches(dependencies.single()))
    }

    // ---- extension DSL ----------------------------------------------------------------------

    @Test
    fun themeDependency_canBeOverriddenInTheExtension() {
        singleProject(
            """
            plugins {
                id 'com.android.library'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'nuadyr.theme'
            }
            nuadyr {
                themeDependency.set('io.github.nuadyr:nuadyr-theme:9.9.9')
            }
            """
        )

        val output = run("report").output

        assertEquals("io.github.nuadyr:nuadyr-theme:9.9.9", value(output, "COORDINATES"))
        assertEquals(listOf("io.github.nuadyr:nuadyr-theme:9.9.9"), dependencies(output))
    }

    @Test
    fun extensionIsReadLazily_valueSetAfterPluginsBlockIsUsed() {
        // The dependency is declared when the Android plugin is applied, before the nuadyr {} block runs.
        singleProject(
            """
            plugins {
                id 'com.android.library'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'nuadyr.theme'
            }
            nuadyr.themeDependency.set('com.example:custom-theme:1.2.3')
            """
        )

        assertEquals(listOf("com.example:custom-theme:1.2.3"), dependencies(run("report").output))
    }

    @Test
    fun addDependencyFalse_addsNothing() {
        singleProject(
            """
            plugins {
                id 'com.android.library'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'nuadyr.theme'
            }
            nuadyr {
                addDependency.set(false)
            }
            """
        )

        val output = run("report").output

        assertEquals("false", value(output, "ADD_DEPENDENCY"))
        assertEquals(emptyList<String>(), dependencies(output))
    }

    // ---- failing gracefully -----------------------------------------------------------------

    @Test
    fun withoutAndroidPlugin_failsWithClearMessage() {
        singleProject(
            """
            plugins {
                id 'nuadyr.theme'
            }
            """
        )

        val result = runAndFail("help")

        assertTrue(result.output, "nuadyr.theme needs com.android.application or com.android.library applied in :." in result.output)
    }

    @Test
    fun withoutAndroidPlugin_inSubproject_namesTheSubproject() {
        write("settings.gradle", "rootProject.name = 'fixture'\ninclude 'app'\n")
        write("build.gradle", "")
        write("app/build.gradle", "plugins { id 'nuadyr.theme' }\n")

        val result = runAndFail("help")

        assertTrue(result.output, "nuadyr.theme needs com.android.application or com.android.library applied in :app." in result.output)
    }

    // ---- Compose compiler plugin ------------------------------------------------------------

    @Test
    fun withoutComposePlugin_warnsButDoesNotFail() {
        singleProject(
            """
            plugins {
                id 'com.android.library'
                id 'nuadyr.theme'
            }
            """
        )

        val result = run("report")

        assertTrue(result.output, "org.jetbrains.kotlin.plugin.compose is not applied in :." in result.output)
        assertEquals(1, dependencies(result.output).size)
    }

    @Test
    fun withComposePlugin_doesNotWarn() {
        singleProject(
            """
            plugins {
                id 'com.android.library'
                id 'org.jetbrains.kotlin.plugin.compose'
                id 'nuadyr.theme'
            }
            """
        )

        val result = run("report")

        assertFalse(result.output, "is not applied" in result.output)
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** A one-project build whose build script is [buildScript], plus a `report` task printing what the plugin did. */
    private fun singleProject(buildScript: String) {
        write("settings.gradle", "rootProject.name = 'fixture'\n")
        write(
            "build.gradle",
            buildScript.trimIndent() + "\n" + """
            tasks.register('report') {
                doLast {
                    // project.extensions, not extensions: inside a task action `extensions` is the task's own.
                    def nuadyr = project.extensions.findByName('nuadyr')
                    println "EXTENSION=${'$'}{nuadyr != null}"
                    if (nuadyr != null) {
                        println "ADD_DEPENDENCY=${'$'}{nuadyr.addDependency.get()}"
                        println "COORDINATES=${'$'}{nuadyr.themeDependency.get()}"
                    }
                    project.configurations.getByName('implementation').allDependencies.each {
                        println "DEPENDENCY=${'$'}{it.group}:${'$'}{it.name}:${'$'}{it.version}"
                    }
                }
            }
            """.trimIndent() + "\n"
        )
    }

    private fun write(path: String, content: String) {
        val file = File(projectDir.root, path)
        file.parentFile.mkdirs()
        file.writeText(content)
    }

    private fun runner(task: String): GradleRunner {
        val runner = GradleRunner.create()
            .withProjectDir(projectDir.root)
            .withPluginClasspath()
            .withArguments(task)
        System.getenv("NUADYR_TEST_GRADLE_VERSION")?.takeIf { it.isNotBlank() }?.let { runner.withGradleVersion(it) }
        return runner
    }

    private fun run(task: String): BuildResult = runner(task).build()

    private fun runAndFail(task: String): BuildResult = runner(task).buildAndFail()

    private fun value(output: String, key: String): String =
        output.lineSequence().firstOrNull { it.startsWith("$key=") }?.removePrefix("$key=")
            ?: error("no $key= line in the build output:\n$output")

    private fun dependencies(output: String): List<String> =
        output.lineSequence().filter { it.startsWith("DEPENDENCY=") }.map { it.removePrefix("DEPENDENCY=") }.toList()

    private companion object {
        val DEFAULT_COORDINATES = Regex("""io\.github\.nuadyr:nuadyr-theme:\S+""")
    }
}
