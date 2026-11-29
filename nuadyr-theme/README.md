# nuadyr.theme

Part of the Nuadyr Camera repository. The commands below run from the repository root.

```
nuadyr-theme/           Android library: Theme.kt + Theme.Nuadyr XML themes (values / values-night)
nuadyr-gradle-plugin/   Gradle plugin `nuadyr.theme` (adds the library to a project)
gradle/                 Gradle wrapper, version catalog (libs.versions.toml), shared publishing script
.github/workflows/      ci.yml (checks on every PR and push to main), publish.yml (releases)
```

## Building and testing

The one Gradle wrapper at the repository root builds everything, the camera app included. You need JDK 17 (builds the code) and JDK 21 (runs the theme tests on Android 15 images), and an Android SDK (platform 35;
set `ANDROID_HOME` or `sdk.dir` in `local.properties`).

```
./gradlew :nuadyr-theme:check :nuadyr-gradle-plugin:check   # compile, lint and tests for the library and the plugin
./gradlew :nuadyr-theme:assemble :nuadyr-gradle-plugin:assemble   # theme AAR + plugin jar
./gradlew :nuadyr-theme:test    # only the theme tests (Robolectric + Compose, no device needed)
./gradlew :nuadyr-gradle-plugin:test   # only the plugin tests (Gradle TestKit)
./gradlew -q :printVersion      # the version this checkout would publish
```

Both modules are subprojects of the one root build, so the plugin is built, tested and published together with the
library. Run a single module with `./gradlew :nuadyr-theme:<task>` or `./gradlew :nuadyr-gradle-plugin:<task>`.

All versions (Kotlin, Android Gradle Plugin, Compose BOM, test libraries) live in `gradle/libs.versions.toml`
and are shared by both builds.

## Versions and releases

There is no version number in the build files. It comes from Git tags:

| Situation | Version |
| --- | --- |
| `-Pversion=1.2.3` (or `v1.2.3`) | `1.2.3` |
| GitHub Actions building tag `v1.2.3` | `1.2.3` |
| Checkout exactly on tag `v1.2.3` | `1.2.3` |
| 4 commits after `v1.2.3` | `1.2.4-SNAPSHOT` |
| No tags, no git, or a shallow clone | `0.0.0-SNAPSHOT` |

Tags must look like `v<MAJOR>.<MINOR>.<PATCH>` with an optional `-prerelease` (`v1.0.0-rc.1`); anything else fails the
build with a clear message. In CI, check out with `fetch-depth: 0` so tags are available.

## Publishing (once the repo is on GitHub)

1. On GitHub, open the repository, then Releases, then "Draft a new release".
   Create a tag such as `v0.1.0` and publish the release.
2. The "Publish" workflow (Actions tab) checks the tag, runs `:nuadyr-theme:check` and `:nuadyr-gradle-plugin:check`, and uploads both artifacts to the
   repository's Packages: `io.github.nuadyr:nuadyr-theme` and `io.github.nuadyr:nuadyr-gradle-plugin`
   (plus the plugin marker, so `id("nuadyr.theme") version "0.1.0"` resolves).
   No token is needed for this: GitHub provides one.

To publish a new version later, create a new release with a new tag (`v0.1.1`, ...).

Optional: add the repository secrets `GRADLE_PUBLISH_KEY` and `GRADLE_PUBLISH_SECRET` and the same workflow also
publishes the plugin to the Gradle Plugin Portal (final releases only, not pre-releases).

Publishing from your own machine also works, with a personal access token (classic) that has `write:packages`:

```
GITHUB_ACTOR=<your-username> GITHUB_TOKEN=<token> ./gradlew -Pversion=0.1.0 publishAllPublicationsToGitHubPackagesRepository
```

To try it without GitHub, publish to a throw-away Maven Local and look at the result:

```
./gradlew -Pversion=0.0.0-local publishToMavenLocal -Dmaven.repo.local=/tmp/nuadyr-m2
find /tmp/nuadyr-m2 -name '*.pom'
```

To use that in a project, add `mavenLocal()` to the repositories in its `settings.gradle.kts` (and drop
`-Dmaven.repo.local` to publish to `~/.m2`).

`./gradlew publishAllPublicationsToGitHubPackagesRepository --dry-run` lists what would be published without
uploading anything.

## Using it from a project

GitHub Packages needs a token to download, even for public repositories: a personal access token (classic)
with `read:packages`. Put it in `~/.gradle/gradle.properties`:

```
gpr.user=<your-username>
gpr.key=<token>
```

`settings.gradle.kts` (replace `Nuadyr/nuadyr-theme` with your owner/repo):

```kotlin
val githubPackages: RepositoryHandler.() -> Unit = {
    maven {
        url = uri("https://maven.pkg.github.com/Nuadyr/nuadyr-theme")
        credentials {
            username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
            password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
        }
    }
}

pluginManagement {
    repositories {
        githubPackages()
        google(); mavenCentral(); gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        githubPackages()
        google(); mavenCentral()
    }
}
```

App `build.gradle.kts`, with Android Gradle Plugin 8.x:

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("nuadyr.theme") version "0.1.0"
}
```

With AGP 9 and newer, Kotlin is built in, so leave out `org.jetbrains.kotlin.android` (AGP 9 rejects it):

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("nuadyr.theme") version "0.1.0"
}
```

The plugin adds the theme library (the same version as the plugin) and Compose Material 3.
The Compose compiler plugin is the project's own, as in any Compose app. It must match the project's Kotlin
version, which is why nuadyr.theme does not bring its own.

Two lines in the app itself:

- `AndroidManifest.xml`: `android:theme="@style/Theme.Nuadyr"` on `<application>`
- In code: wrap your content in `NuadyrTheme { }`

## Supported versions

Supported: Android 15 (API 35) and newer (`minSdk = 35`), Gradle 8.9 and newer, Android Gradle Plugin 8.7 and newer (including 9.x), Kotlin 2.0.21 and newer.
Older versions are not supported; the plugin stops with a clear message on Gradle older than 8.9.
CI runs the plugin tests on Gradle 8.9 and on a current release.

The plugin only adds a dependency. It does not touch the Android DSL or the Kotlin and Compose plugins,
so newer AGP and Kotlin releases don't affect it.

Notes:

- The library brings Compose BOM 2024.12.01 as a minimum. A project that declares its own, newer Compose BOM
  (as Compose apps normally do) gets that one instead.
- If the build says the library needs a higher `compileSdk`, raise it. The library is built with `compileSdk = 35`.
- To use a different library version: `nuadyr { themeDependency.set("io.github.nuadyr:nuadyr-theme:0.1.1") }`
- `app_name` is not provided: keep `strings.xml` in each app.

## Keeping versions current

Nothing in the repository pins a version by hand. `.github/dependabot.yml` opens weekly pull requests for
`gradle/libs.versions.toml` (Kotlin, Android Gradle Plugin, Compose BOM, test libraries), the Gradle wrapper and the
GitHub Actions. The "Dependabot auto-merge" workflow turns on auto-merge for minor and patch updates, so they are
merged as soon as CI is green. Major updates wait for you.

One-time setup in the GitHub repository settings: enable "Allow auto-merge", and protect `main` with the CI jobs
as required status checks (without required checks, auto-merge merges immediately).

## Resource names

The library sets `resourcePrefix = "nuadyr_"`, so every XML resource it ships starts with `nuadyr_` and cannot collide
with your app's or another library's. The one public style keeps its name, `Theme.Nuadyr`.

If you referenced the old names, update them:

| Before | After |
| --- | --- |
| `@color/window_background` | `@color/nuadyr_window_background` |
| `@color/ic_launcher_background` | `@color/nuadyr_ic_launcher_background` |

## License

Apache License 2.0. See [LICENSE](LICENSE) (a copy sits in `nuadyr-theme/` and `nuadyr-gradle-plugin/`).
