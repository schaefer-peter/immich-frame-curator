pluginManagement {
    val spotbugsPluginVersion = providers.gradleProperty("spotbugsPluginVersion").get()
    plugins {
        id("com.github.spotbugs") version spotbugsPluginVersion
    }
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "immich-frame-curator"
