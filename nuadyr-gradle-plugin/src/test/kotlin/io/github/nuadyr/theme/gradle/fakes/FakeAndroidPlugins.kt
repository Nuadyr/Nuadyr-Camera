package io.github.nuadyr.theme.gradle.fakes

import org.gradle.api.Plugin
import org.gradle.api.Project

// Stand-ins for the real plugins, registered under their real ids in
// src/test/resources/META-INF/gradle-plugins. NuadyrThemePlugin only asks "is plugin X applied?" and adds a
// dependency to `implementation`, so these are enough to test it without an Android SDK or network access.
// The Java plugins give the fixture projects the `implementation` configuration the real ones provide.

class FakeAndroidLibraryPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.pluginManager.apply("java-library")
    }
}

class FakeAndroidApplicationPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.pluginManager.apply("java")
    }
}

class FakeComposeCompilerPlugin : Plugin<Project> {
    override fun apply(target: Project) = Unit
}
