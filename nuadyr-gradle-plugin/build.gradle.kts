import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.plugin.devel.tasks.PluginUnderTestMetadata

plugins {
    `java-gradle-plugin`
    // The same Kotlin as :nuadyr-theme (see gradle/libs.versions.toml), not the one embedded in Gradle.
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.sam.with.receiver)
    `maven-publish`
    alias(libs.plugins.gradle.plugin.publish)
}

// Version (from Git tags), group, POM metadata and the GitHub Packages repository.
apply(from = "../gradle/nuadyr-publishing.gradle.kts")

description = "Gradle plugin that adds the Nuadyr Material 3 theme library to Android projects."

kotlin {
    jvmToolchain(17)
}

// What kotlin-dsl would do for us: lambdas for Gradle's Action<T> take T as `this`
// (project.afterEvaluate { pluginManager.hasPlugin(...) }).
samWithReceiver {
    annotation("org.gradle.api.HasImplicitReceiver")
}

// Lets the plugin know its own version, so it adds the matching theme library.
// Both artifacts are published from the same tag, so the versions always match.
tasks.jar {
    manifest {
        attributes("Implementation-Version" to project.version)
    }
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    useJUnit()
    testLogging {
        events("failed", "skipped")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

// Read outside gradlePlugin {}: inside it, `extra` would resolve to the extension's own extras.
val repositoryUrl = extra["nuadyr.repositoryUrl"] as String

// GradleRunner.withPluginClasspath() injects the main source set only. The test source set also holds stand-ins
// for the Android and Compose plugins (registered under their real ids), so the fixture builds in the tests need
// neither an Android SDK nor network access. Add it to the injected classpath.
tasks.named<PluginUnderTestMetadata>("pluginUnderTestMetadata") {
    pluginClasspath.from(sourceSets["test"].output)
}

gradlePlugin {
    website.set(repositoryUrl)
    vcsUrl.set("$repositoryUrl.git")

    // The tests build throw-away projects with GradleRunner (TestKit).
    testSourceSets(sourceSets["test"])

    plugins {
        register("nuadyrTheme") {
            id = "nuadyr.theme"
            implementationClass = "io.github.nuadyr.theme.gradle.NuadyrThemePlugin"
            displayName = "Nuadyr theme"
            description = "Adds the Nuadyr Material 3 theme library to Android projects."
            tags.set(listOf("android", "compose", "material3", "theme"))
        }
    }
}
