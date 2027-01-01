pluginManagement {
    val spotbugsPluginVersion = providers.gradleProperty("spotbugsPluginVersion").get()
    val quarkusPlatformVersion = providers.gradleProperty("quarkusPlatformVersion").get()
    plugins {
        id("com.github.spotbugs") version spotbugsPluginVersion
        id("io.quarkus") version quarkusPlatformVersion
    }
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "immich-frame-curator"

include("manifest")
include("curator")

// The sidecar module is added by its own ticket; include it automatically once present.
if (file("aura-sync-sidecar").isDirectory) {
    include("aura-sync-sidecar")
}
