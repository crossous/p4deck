import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType

plugins {
    id("org.jetbrains.kotlin.jvm") version "2.4.21"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.p4deck"
version = "0.3.2"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// Builds against a local IDE when riderPath (or P4DECK_RIDER_PATH) is set, else downloads
// IntelliJ IDEA platformVersion. P4Deck uses platform APIs only, so either works.
val riderPath: String? = providers.gradleProperty("riderPath")
    .orElse(providers.environmentVariable("P4DECK_RIDER_PATH")).orNull?.takeIf { it.isNotBlank() }
val platformVersion = providers.gradleProperty("platformVersion")

dependencies {
    intellijPlatform {
        if (riderPath != null) local(riderPath) else intellijIdea(platformVersion)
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
        // Computed while configuring (a lambda calling a script function breaks the configuration cache).
        changeNotes = changeNotesHtml(
            providers.fileContents(rootProject.layout.projectDirectory.file("../CHANGELOG.md")).asText.get(),
            project.version.toString(),
        )
    }
    // Secrets come from the environment (CI secrets or the local shell), never from files in the repo.
    // Values piped in from Windows PowerShell start with a byte order mark, which the signer
    // cannot parse (NullPointerException), so it is dropped.
    signing {
        certificateChain = providers.environmentVariable("P4DECK_CERTIFICATE_CHAIN").map { it.removePrefix("﻿") }
        privateKey = providers.environmentVariable("P4DECK_PRIVATE_KEY").map { it.removePrefix("﻿") }
        password = providers.environmentVariable("P4DECK_PRIVATE_KEY_PASSWORD").map { it.removePrefix("﻿") }
    }
    publishing {
        token = providers.environmentVariable("P4DECK_PUBLISH_TOKEN")
    }
    // ./gradlew verifyPlugin checks binary compatibility with these IDEs (downloaded on first use).
    pluginVerification {
        ides {
            val verifyVersion = providers.gradleProperty("verifyVersion").orElse(platformVersion).get()
            for (type in listOf(IntelliJPlatformType.IntellijIdea, IntelliJPlatformType.Rider)) {
                create(type, verifyVersion)
            }
        }
    }
}

/** The CHANGELOG.md section of [version] as HTML: `- ` bullets (with indented continuation lines) and `code`. */
fun changeNotesHtml(changelog: String, version: String): String {
    val section = changelog.substringAfter("\n## $version\n", "").substringBefore("\n## ")
    val items = mutableListOf<String>()
    for (line in section.lines()) {
        when {
            line.startsWith("- ") -> items += line.removePrefix("- ").trim()
            line.isNotBlank() && items.isNotEmpty() -> items[items.lastIndex] += " " + line.trim()
        }
    }
    fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace(Regex("`([^`]+)`"), "<code>$1</code>")
    return if (items.isEmpty()) "" else items.joinToString("", "<ul>", "</ul>") { "<li>${html(it)}</li>" }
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
