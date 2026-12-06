import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "io.github.carloslimajlle.liquimanager"
version = providers.gradleProperty("pluginVersion").get()

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    // Only the LiquiManager artifacts come from ~/.m2; everything else from the public repositories.
    mavenLocal {
        content { includeGroup("io.github.carloslimajlle.liquimanager") }
    }
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

val lqmVersion = providers.gradleProperty("lqmVersion").get()
val liquibaseVersion = providers.gradleProperty("liquibaseVersion").get()

dependencies {
    // The same engine the API, the CLI and the starter run: a finding here is the finding the pipeline will report.
    implementation("io.github.carloslimajlle.liquimanager:lqm-core-client:$lqmVersion")
    // The engine declares Liquibase as `provided`; whoever embeds it brings it. Pinned, see gradle.properties.
    implementation("org.liquibase:liquibase-core:$liquibaseVersion")
    // The local-database actions open the developer's own database: PostgreSQL and SQL Server, the engines the product targets.
    implementation("org.postgresql:postgresql:${property("postgresqlVersion")}")
    implementation("com.microsoft.sqlserver:mssql-jdbc:${property("mssqlJdbcVersion")}")

    intellijPlatform {
        val local = providers.gradleProperty("platformLocalPath").orNull
        if (local.isNullOrBlank()) {
            intellijIdeaCommunity(providers.gradleProperty("platformVersion"))
        } else {
            local(local)
        }
        testFramework(TestFrameworkType.Platform)
    }

    testImplementation("junit:junit:4.13.2")
    // The platform test framework needs it at run time and does not bring it.
    testImplementation("org.opentest4j:opentest4j:1.3.0")
}

intellijPlatform {
    pluginConfiguration {
        version = providers.gradleProperty("pluginVersion")
        ideaVersion {
            sinceBuild = "242"
            untilBuild = provider { null }
        }
    }
    // Both start an IDE or fetch extra artifacts during the build, and the plugin has neither forms nor a
    // settings page worth indexing for search.
    buildSearchableOptions = false
    instrumentCode = false
}

tasks {
    withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.release = 21
    }
    test {
        // DefaultPoliciesTest compares the embedded package with the server seed in lqm-api.
        systemProperty("lqm.repositoryRoot", rootDir.parentFile.absolutePath)
    }
}
