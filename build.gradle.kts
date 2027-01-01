import com.github.spotbugs.snom.Confidence
import com.github.spotbugs.snom.Effort
import com.github.spotbugs.snom.SpotBugsExtension
import com.github.spotbugs.snom.SpotBugsTask
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.plugins.quality.Checkstyle
import org.gradle.api.plugins.quality.CheckstyleExtension
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion

plugins {
    base
    id("com.github.spotbugs") apply false
}

group = "dev.schaefer.immich"
version = "0.1.0-SNAPSHOT"

allprojects {
    group = "dev.schaefer.immich"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "checkstyle")
    apply(plugin = "com.github.spotbugs")

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.add("-parameters")
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
    }

    extensions.configure<CheckstyleExtension> {
        toolVersion = "14.6.0"
        configFile = rootProject.file("config/checkstyle/checkstyle.xml")
        maxWarnings = 0
    }

    tasks.withType<Checkstyle>().configureEach {
        ignoreFailures = false
        reports {
            xml.required.set(true)
            html.required.set(true)
        }
    }

    extensions.configure<SpotBugsExtension> {
        toolVersion = "4.10.5"
        effort = Effort.valueOf("MAX")
        reportLevel = Confidence.valueOf("MEDIUM")
        excludeFilter = rootProject.file("config/spotbugs/exclude.xml")
    }

    tasks.withType<SpotBugsTask>().configureEach {
        ignoreFailures = false
    }

    // Production code is analyzed only; test code is covered by Checkstyle and JUnit.
    tasks.withType<SpotBugsTask>().configureEach {
        if (name == "spotbugsMain") {
            reports {
                create("html") {
                    required.set(true)
                }
                create("xml") {
                    required.set(true)
                }
            }
        }
        if (name == "spotbugsTest") {
            enabled = false
        }
    }
}
