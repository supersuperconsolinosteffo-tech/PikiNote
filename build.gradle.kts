import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    java
}

val pluginVersion: String by project
val paperApiVersion: String by project

group = "dev.pikinote"
version = pluginVersion

base {
    archivesName.set("PikiNote")
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Xlint:-processing", "-Werror"))
}

tasks.processResources {
    filteringCharset = "UTF-8"
    inputs.property("version", project.version.toString())

    filesMatching("plugin.yml") {
        expand("version" to project.version.toString())
    }

    // Package the approved, unmodified root NBS arrangements verbatim under songs/
    from(rootProject.layout.projectDirectory) {
        include(
            "jingle_bells_starlight.nbs",
            "We-Wish-You-A-Merry-Christmas.nbs",
            "Deck-The-Halls.nbs"
        )
        into("songs")
    }
}

tasks.jar {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    manifest {
        attributes(
            "Implementation-Title" to "PikiNote",
            "Implementation-Version" to project.version.toString(),
            "Minecraft-Version" to "1.21.11",
            "Paper-API-Version" to paperApiVersion
        )
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("pikinote.repoRoot", rootProject.layout.projectDirectory.asFile.absolutePath)
    testLogging {
        events(TestLogEvent.PASSED, TestLogEvent.SKIPPED, TestLogEvent.FAILED)
        exceptionFormat = TestExceptionFormat.FULL
        showCauses = true
        showExceptions = true
        showStackTraces = true
    }
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) {}
        override fun beforeTest(testDescriptor: TestDescriptor) {}
        override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {}
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (suite.parent == null) {
                println(
                    "Test summary: ${result.resultType} " +
                        "(${result.testCount} tests, " +
                        "${result.successfulTestCount} passed, " +
                        "${result.failedTestCount} failed, " +
                        "${result.skippedTestCount} skipped)"
                )
            }
        }
    })
}
