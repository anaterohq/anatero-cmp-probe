pluginManagement {
    repositories {
        mavenCentral()
        google()
        gradlePluginPortal()
    }
}

plugins {
    id("com.anatero") version "2.5.0-2"
}

rootProject.name = "anatero-cmp-probe"

include(":probe-model")
include(":probe")
include(":probe-noop")
include(":probe-cli")

// Lantern, a sample Compose app with probe's flows: the shared UI, and its Android and desktop apps.
include(":sample:lantern")
include(":sample:android")
include(":sample:desktop")

val releaseVersion = providers.fileContents(layout.rootDirectory.file("version.properties")).asText.get()
    .lines().single { it.startsWith("version=") }.substringAfter('=').trim()
gradle.beforeProject { version = releaseVersion }
