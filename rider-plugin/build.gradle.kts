plugins {
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.p4deck"
version = "0.3.0"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

val riderPath = providers.gradleProperty("riderPath")
    .orElse(providers.environmentVariable("P4DECK_RIDER_PATH"))

dependencies {
    intellijPlatform {
        local(riderPath)
        // Built-in web server, for links from review documents (RestService).
        bundledModule("intellij.platform.builtInServer.impl")
        // Embedded browser for review figures; optional at run time (see plugin.xml).
        bundledPlugin("com.intellij.modules.jcef")
    }
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The 2026.3 platform runs on Java 25; the IntelliJ Platform plugin sets the Kotlin target to match.
java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
            untilBuild = provider { null }
        }
    }
}

// ./gradlew runIde -PrunIdeProject=<folder or solution> opens it in the sandbox IDE.
val runIdeProject = providers.gradleProperty("runIdeProject")
tasks.runIde {
    val project = runIdeProject
    argumentProviders += CommandLineArgumentProvider { listOfNotNull(project.orNull) }
}

val integrationEnv = listOf("P4DECK_IT_DIR", "P4DECK_IT_FILE").associateWith { providers.environmentVariable(it) }

tasks.test {
    useJUnitPlatform()
    testLogging { showStandardStreams = true }
    integrationEnv.forEach { (name, value) -> value.orNull?.let { environment(name, it) } }
}
