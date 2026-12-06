plugins {
    // Downloads a JDK 21 when the machine has none: the plugin is compiled for the JVM the IDE runs on.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "lqm-intellij"
