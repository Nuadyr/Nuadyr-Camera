plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// The version comes from the release tag. build.yml passes a tag such as v1.2.3 as RELEASE_TAG, and Android only
// installs an APK over an older one when its versionCode is higher, so the code is derived from the tag:
// v1.2.3 becomes versionName "1.2.3" and versionCode 1_002_003 (each part 0 to 999, no leading zeros, so two
// different tags can never share a code). A tag in any other form fails the build rather than ship a version that
// could not update. Builds without a tag (local, CI checks, manual runs) are development builds with the fixed
// version below.
val releaseVersion: Pair<Int, String>? = providers.environmentVariable("RELEASE_TAG").orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?.let { tag ->
        val match = Regex("""v(0|[1-9]\d{0,2})\.(0|[1-9]\d{0,2})\.(0|[1-9]\d{0,2})""").matchEntire(tag)
            ?: throw GradleException(
                "The release tag '$tag' is not of the form vMAJOR.MINOR.PATCH (for example v1.2.3), " +
                    "so no versionCode can be derived from it.",
            )
        val (major, minor, patch) = match.destructured
        Pair(major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt(), "$major.$minor.$patch")
    }

android {
    namespace = "io.github.nuadyr.camera"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.nuadyr.camera"
        // Android 15, the same floor as :nuadyr-theme.
        minSdk = 35
        targetSdk = 35
        versionCode = releaseVersion?.first ?: 1
        versionName = releaseVersion?.second ?: "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Known issues live in the baseline, so lint only fails on new ones.
    lint {
        baseline = file("lint-baseline.xml")
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":camerakit"))
    implementation(project(":nuadyr-theme")) // NuadyrTheme + Theme.Nuadyr; exposes Compose Material 3 via `api`

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
}
