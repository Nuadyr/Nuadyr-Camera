import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
}

// Version (from Git tags), group, POM metadata and the GitHub Packages repository.
apply(from = "../gradle/nuadyr-publishing.gradle.kts")

description = "Nuadyr Material 3 theme for Jetpack Compose: colour schemes, typography and XML themes."

android {
    namespace = "io.github.nuadyr.theme"
    compileSdk = 35

    // Every XML resource in this library starts with nuadyr_ (Theme.Nuadyr is the one public style),
    // so it can never collide with a resource of the app or of another library.
    resourcePrefix = "nuadyr_"

    defaultConfig {
        // Android 15 (API 35) is the lowest supported version, the same level the library is compiled against.
        minSdk = 35
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            // Robolectric needs the merged resources and manifest to run Compose and resource tests on the JVM.
            isIncludeAndroidResources = true
        }
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

androidComponents {
    // The Compose test activity (ui-test-manifest) is only added to debug, and the tests do not
    // depend on the build type, so the release unit tests would only fail without adding anything.
    beforeVariants(selector().withBuildType("release")) { variantBuilder ->
        variantBuilder.enableUnitTest = false
    }
}

kotlin {
    jvmToolchain(17)
}

// Robolectric's Android 15 (SDK 35) images need Java 21 to run. The library still compiles to Java 17 bytecode;
// only the JVM that executes the unit tests is newer. Needs a JDK 21 installed (CI installs 17 and 21).
val toolchainService = the<JavaToolchainService>()
tasks.withType<Test>().configureEach {
    javaLauncher.set(toolchainService.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}

dependencies {
    // `api` so consuming apps get Compose Material 3 without declaring it again.
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.material3)
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.ui)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

afterEvaluate {
    publishing {
        publications {
            register<MavenPublication>("release") {
                from(components["release"])
                artifactId = "nuadyr-theme"
            }
        }
    }
}
