pluginManagement {
    val spotbugsPluginVersion = providers.gradleProperty("spotbugsPluginVersion").get()
    plugins {
        id("com.github.spotbugs") version spotbugsPluginVersion
        id("io.quarkus") version "4.0.2.1"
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
