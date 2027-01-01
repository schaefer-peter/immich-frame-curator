plugins {
    id("io.quarkus")
}

dependencies {
    implementation(project(":manifest"))
    implementation(enforcedPlatform("io.quarkus.platform:quarkus-bom:4.0.2.1"))

    implementation("io.quarkus:quarkus-arc")
    implementation("io.quarkus:quarkus-rest-client-jackson")
    implementation("io.quarkus:quarkus-scheduler")
    implementation("io.quarkus:quarkus-jackson")

    testImplementation("io.quarkus:quarkus-junit5")
}

tasks.test {
    systemProperty("java.util.logging.manager", "org.jboss.logmanager.LogManager")
}
