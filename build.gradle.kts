plugins {
    base
    // Declared here (not applied) so the Android and Kotlin plugins load once, with one version, for every module.
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.sam.with.receiver) apply false
}

// Version (from Git tags), group and reproducible-archive settings, shared with :nuadyr-theme and :nuadyr-gradle-plugin.
apply(from = "gradle/nuadyr-publishing.gradle.kts")
