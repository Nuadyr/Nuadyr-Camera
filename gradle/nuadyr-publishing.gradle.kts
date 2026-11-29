/*
 * Shared by the root build, :nuadyr-theme and the nuadyr-gradle-plugin build, so both artifacts are
 * versioned, described and published the same way. Apply it right after the `plugins {}` block:
 *
 *     apply(from = "../gradle/nuadyr-publishing.gradle.kts")
 *
 * What it does:
 *  - sets `group` and derives `version` (see resolveVersion below)
 *  - makes archives reproducible (no timestamps, stable file order)
 *  - when `maven-publish` is applied: adds the GitHub Packages repository and complete POM metadata
 *    (name, description, URL, license, developers, SCM, issue tracker) to every Maven publication
 *  - adds `./gradlew printVersion`
 *
 * It exposes `nuadyr.repositorySlug` ("owner/repo") and `nuadyr.repositoryUrl` through `extra`.
 */

import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.api.tasks.bundling.AbstractArchiveTask

// ---------------------------------------------------------------------------------------------
// Version, driven by Git tags
// ---------------------------------------------------------------------------------------------

// Fallback for local builds outside GitHub Actions. In Actions, GITHUB_REPOSITORY is used instead.
val defaultRepository = "Nuadyr/nuadyr-theme"

val semverPattern = Regex("""\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?(\+[0-9A-Za-z.-]+)?""")

fun parseVersion(raw: String): String? = raw.trim().removePrefix("v").takeIf { semverPattern.matches(it) }

fun requireVersion(raw: String, source: String): String = parseVersion(raw)
    ?: throw GradleException(
        "Invalid version '$raw' (from $source). " +
            "Use MAJOR.MINOR.PATCH with an optional -prerelease, optionally prefixed with 'v', for example v1.2.3."
    )

fun gitOutput(vararg args: String): String? = try {
    val output = providers.exec {
        commandLine("git", *args)
        workingDir(projectDir)
        isIgnoreExitValue = true
    }
    if (output.result.get().exitValue == 0) {
        output.standardOutput.asText.get().trim().ifEmpty { null }
    } else {
        null
    }
} catch (e: Exception) {
    // git is not installed, or this is not a checkout.
    null
}

/**
 * In order of precedence:
 *  1. -Pversion=1.2.3 (a leading "v" is dropped, so -Pversion=v1.2.3 works too)
 *  2. GitHub Actions running for a tag: GITHUB_REF_TYPE=tag, GITHUB_REF_NAME=v1.2.3
 *  3. git describe: exactly on tag v1.2.3 -> 1.2.3; N commits after it -> 1.2.4-SNAPSHOT
 *  4. 0.0.0-SNAPSHOT (no tags, no git, or a shallow clone without tags)
 */
fun resolveVersion(): String {
    val explicit = project.version.toString()
    if (explicit.isNotEmpty() && explicit != "unspecified") {
        return requireVersion(explicit, "-Pversion")
    }

    val refType = providers.environmentVariable("GITHUB_REF_TYPE").orNull
    val refName = providers.environmentVariable("GITHUB_REF_NAME").orNull
    if (refType == "tag" && !refName.isNullOrBlank()) {
        return requireVersion(refName, "GITHUB_REF_NAME")
    }

    val described = gitOutput("describe", "--tags", "--long", "--match", "v[0-9]*")
    val match = described?.let { Regex("""^(v.+)-(\d+)-g[0-9a-f]+$""").matchEntire(it) }
    val tagVersion = match?.let { parseVersion(it.groupValues[1]) }
    if (match != null && tagVersion != null) {
        if (match.groupValues[2].toInt() == 0) return tagVersion
        val core = Regex("""^(\d+)\.(\d+)\.(\d+)$""").matchEntire(tagVersion)
        return if (core != null) {
            val (major, minor, patch) = core.destructured
            "$major.$minor.${patch.toInt() + 1}-SNAPSHOT"
        } else {
            "$tagVersion-SNAPSHOT"
        }
    }

    return "0.0.0-SNAPSHOT"
}

group = "io.github.nuadyr"
version = resolveVersion()

tasks.register("printVersion") {
    group = "help"
    description = "Prints the version this build would publish."
    val resolved = project.version.toString()
    doLast { println(resolved) }
}

// ---------------------------------------------------------------------------------------------
// Reproducible archives
// ---------------------------------------------------------------------------------------------

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// ---------------------------------------------------------------------------------------------
// Repository and POM metadata
// ---------------------------------------------------------------------------------------------

val repositorySlug = providers.environmentVariable("GITHUB_REPOSITORY").getOrElse(defaultRepository)
val repositoryUrl = "https://github.com/$repositorySlug"
val repositoryOwner = repositorySlug.substringBefore('/')

extra["nuadyr.repositorySlug"] = repositorySlug
extra["nuadyr.repositoryUrl"] = repositoryUrl

plugins.withId("maven-publish") {
    val hasPackagesCredentials = listOf("GITHUB_ACTOR", "GITHUB_TOKEN").all {
        !providers.environmentVariable(it).orNull.isNullOrBlank()
    }

    extensions.configure<PublishingExtension> {
        repositories {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/$repositorySlug")
                credentials {
                    // Empty (not null) when unset, so Gradle's own "credentials not configured" validation does not
                    // fire first; the doFirst check below explains what to set.
                    username = providers.environmentVariable("GITHUB_ACTOR").getOrElse("")
                    password = providers.environmentVariable("GITHUB_TOKEN").getOrElse("")
                }
            }
        }

        // configureEach also covers publications registered later (the Android "release" one, the plugin marker).
        publications.withType<MavenPublication>().configureEach {
            pom {
                // convention: the Gradle plugin marker publication sets its own name and description.
                name.convention(project.name)
                description.convention(provider { project.description ?: project.name })
                url.set(repositoryUrl)
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer {
                        id.set(repositoryOwner.lowercase())
                        name.set(repositoryOwner)
                        url.set("https://github.com/$repositoryOwner")
                    }
                }
                scm {
                    url.set(repositoryUrl)
                    connection.set("scm:git:$repositoryUrl.git")
                    developerConnection.set("scm:git:ssh://git@github.com/$repositorySlug.git")
                }
                issueManagement {
                    system.set("GitHub Issues")
                    url.set("$repositoryUrl/issues")
                }
            }
        }
    }

    // Fail early with a clear message instead of an HTTP 401 from GitHub.
    tasks.withType<PublishToMavenRepository>().configureEach {
        doFirst {
            if (repository.name == "GitHubPackages" && !hasPackagesCredentials) {
                throw GradleException(
                    "Publishing to GitHub Packages needs the GITHUB_ACTOR and GITHUB_TOKEN environment variables " +
                        "(a token with write:packages). In GitHub Actions both are provided by the workflow."
                )
            }
        }
    }
}
