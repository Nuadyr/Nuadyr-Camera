package io.github.nuadyr.theme.gradle

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.Property

/**
 * Configuration for the plugin:
 *
 * ```
 * nuadyr {
 *     themeDependency.set("io.github.nuadyr:nuadyr-theme:0.2.0")
 * }
 * ```
 */
abstract class NuadyrThemeExtension {
    /** Maven coordinates of the theme library. Defaults to the version this plugin was released with. */
    abstract val themeDependency: Property<String>

    /** Set to false to skip adding the dependency (e.g. if the project declares it itself). */
    abstract val addDependency: Property<Boolean>
}

/**
 * Deliberately small: it only adds a dependency. It does not touch the Android DSL, the Kotlin plugin
 * or the Compose compiler plugin, so it is independent of the AGP and Kotlin versions the project uses
 * (including AGP 9 with built-in Kotlin).
 */
class NuadyrThemePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        requireSupportedGradle(project)

        val extension = project.extensions.create("nuadyr", NuadyrThemeExtension::class.java)
        extension.themeDependency.convention(DEFAULT_THEME_DEPENDENCY)
        extension.addDependency.convention(true)

        // withPlugin fires immediately if the Android plugin is already applied,
        // or later if it is applied after this one, so ordering in `plugins {}` doesn't matter.
        ANDROID_PLUGIN_IDS.forEach { id ->
            project.pluginManager.withPlugin(id) {
                // addProvider is lazy: the extension block in the build script is read before resolution.
                project.dependencies.addProvider(
                    "implementation",
                    project.provider {
                        if (extension.addDependency.get()) extension.themeDependency.get() else null
                    },
                )
            }
        }

        project.afterEvaluate {
            if (ANDROID_PLUGIN_IDS.none { pluginManager.hasPlugin(it) }) {
                throw GradleException(
                    "nuadyr.theme needs com.android.application or com.android.library applied in ${project.path}.",
                )
            }
            // Calling NuadyrTheme { } needs the Compose compiler plugin, in the version matching the project's
            // Kotlin. Every Compose project already has it, so it is the project's to declare, never ours:
            // bundling a fixed version here would clash with newer Kotlin versions.
            if (!pluginManager.hasPlugin(COMPOSE_PLUGIN_ID)) {
                project.logger.warn(
                    "nuadyr.theme: $COMPOSE_PLUGIN_ID is not applied in ${project.path}. " +
                        "Add id(\"$COMPOSE_PLUGIN_ID\") to the plugins block if this module calls NuadyrTheme { }.",
                )
            }
        }
    }

    private fun requireSupportedGradle(project: Project) {
        val parts = project.gradle.gradleVersion.split('.', '-').mapNotNull { it.toIntOrNull() }
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        if (major < MIN_GRADLE_MAJOR || (major == MIN_GRADLE_MAJOR && minor < MIN_GRADLE_MINOR)) {
            throw GradleException(
                "nuadyr.theme requires Gradle $MIN_GRADLE_MAJOR.$MIN_GRADLE_MINOR or newer " +
                    "(this build uses ${project.gradle.gradleVersion}).",
            )
        }
    }

    private companion object {
        // Version comes from the jar manifest; the fallback only applies when the plugin runs from source.
        val DEFAULT_THEME_DEPENDENCY =
            "io.github.nuadyr:nuadyr-theme:" + (NuadyrThemePlugin::class.java.`package`?.implementationVersion ?: "0.1.0")
        const val COMPOSE_PLUGIN_ID = "org.jetbrains.kotlin.plugin.compose"
        const val MIN_GRADLE_MAJOR = 8
        const val MIN_GRADLE_MINOR = 9
        val ANDROID_PLUGIN_IDS = listOf("com.android.application", "com.android.library")
    }
}
