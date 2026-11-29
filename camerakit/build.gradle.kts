import org.gradle.api.tasks.compile.JavaCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

// Build script for the vendored CameraKit fork (https://github.com/CameraKit/camerakit-android).
// It replaces the original Groovy build.gradle (AGP 3.2.1, Kotlin 1.3, jcenter, Bintray) so the module builds
// with the same AGP / Kotlin / SDK levels as the rest of this project. No library source is changed
// apart from the native include fix described in the root README.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.camerakit" // was `package="com.camerakit"` in AndroidManifest.xml
    compileSdk = 35

    defaultConfig {
        minSdk = 35
        externalNativeBuild {
            cmake {
                // Keep native libraries loadable on devices with 16 KB memory pages.
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // Vendored legacy code: known issues live in the baseline, so lint only fails on new ones.
    lint {
        baseline = file("lint-baseline.xml")
    }
}

kotlin {
    jvmToolchain(17)
}

// src/main/java/com/wonderkiln/** is a leftover of CameraKit's pre-1.0 code base. It targets the removed
// android.support / Google Play Services Vision APIs and classes that no longer exist in this tree,
// and nothing else references it, so it is not compiled.
tasks.withType<JavaCompile>().configureEach { exclude("com/wonderkiln/**") }
tasks.withType<KotlinCompile>().configureEach { exclude("com/wonderkiln/**") }

dependencies {
    api(libs.androidx.annotation)
    api(libs.jpegkit)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.mockito.core)
}
