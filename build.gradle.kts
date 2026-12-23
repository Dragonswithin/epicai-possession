/*
 * Builds the EpicAI Possession Paper plugin against EpicAI-Core's public API only.
 *
 * Inputs: -PpaperApiVersion (Core's reviewed Paper pin) and -PepicAiCoreApiJar (or the
 * EPIC_AI_CORE_API_JAR environment variable), the exact epicai-core-api jar Core's apiJar task
 * built; scripts/build.sh supplies both, so the plugin pins nothing of its own but Core.
 *
 * The plugin jar is also a program: its main class, ai.epic.possession.tools.ToolMcp, connects an
 * AI assistant to the running plugin (README.md, "Connect an assistant"). It runs without Paper
 * and Core, on the JDK alone.
 *
 * Two boundary checks run with `check` and `assemble`. verifyEpicAiCoreApiBoundary keeps every
 * Core reference on the public API: sources may name no ai.epic.core package but
 * ai.epic.core.api, the API jar must hold only API classes, and the plugin jar must bundle no
 * Core class. verifyPaperBoundary keeps Paper in the bootstrap package ai.epic.possession.paper:
 * no other main or test source may name a Paper, Bukkit, Adventure or Brigadier package. Tests
 * run on JUnit with the Core API jar and no Paper on their classpath, so the Paper-free code
 * they cover is proved to run without Paper.
 */
import java.util.zip.ZipFile

plugins {
    java
}

group = "ai.epic"
version = "0.1.0-SNAPSHOT"

val paperApiVersion = providers.gradleProperty("paperApiVersion").orNull
    ?: throw GradleException(
        "Set -PpaperApiVersion to Core's reviewed Paper pin; scripts/build.sh does this."
    )
val epicAiCoreApiJarPath = providers.gradleProperty("epicAiCoreApiJar")
    .orElse(providers.environmentVariable("EPIC_AI_CORE_API_JAR"))
    .orNull
    ?: throw GradleException(
        "Set -PepicAiCoreApiJar=/path/to/epicai-core-api.jar or EPIC_AI_CORE_API_JAR; " +
            "Possession compiles against EpicAI-Core's API artifact only."
    )
val epicAiCoreApiJar = file(epicAiCoreApiJarPath)
if (!epicAiCoreApiJar.isFile) {
    throw GradleException("EpicAI-Core API artifact does not exist: $epicAiCoreApiJar")
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly(files(epicAiCoreApiJar))
    testImplementation(files(epicAiCoreApiJar))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.11.4")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(25)
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    from("LICENSE") { into("META-INF") }
    manifest.attributes("Main-Class" to "ai.epic.possession.tools.ToolMcp")
}

tasks.processResources {
    val expansionProperties = mapOf("version" to project.version.toString())
    inputs.properties(expansionProperties)
    filesMatching("plugin.yml") {
        expand(expansionProperties)
    }
}

val verifyEpicAiCoreApiBoundary = tasks.register("verifyEpicAiCoreApiBoundary") {
    group = "verification"
    description = "Proves every EpicAI-Core reference and artifact stays on the public API."
    dependsOn(tasks.jar)
    // Locals only: a task action may not capture the build script under the configuration cache.
    val root = layout.projectDirectory.asFile
    val apiJar = epicAiCoreApiJar
    val sources = fileTree(root) {
        include("src/**/*.java")
        exclude("**/build/**")
    }
    val pluginJar = tasks.jar.flatMap { it.archiveFile }
    inputs.files(sources)
    inputs.file(apiJar)
    inputs.file(pluginJar)
    doLast {
        val coreReference = Regex("""ai\.epic\.core(?:\.[A-Za-z_][A-Za-z0-9_]*)+""")
        val forbiddenReferences = sources.files.flatMap { source ->
            coreReference.findAll(source.readText()).mapNotNull { match ->
                val reference = match.value
                if (reference == "ai.epic.core.api" || reference.startsWith("ai.epic.core.api.")) {
                    null
                } else {
                    "${source.relativeTo(root)}: $reference"
                }
            }.toList()
        }
        if (forbiddenReferences.isNotEmpty()) {
            throw GradleException(
                "Possession may reference only ai.epic.core.api:\n" +
                    forbiddenReferences.sorted().joinToString("\n")
            )
        }
        ZipFile(apiJar).use { archive ->
            val entries = archive.entries().asSequence().filter { !it.isDirectory }.toList()
            val runtimeEntries = entries.map { it.name }.filter {
                it.startsWith("ai/epic/core/") && !it.startsWith("ai/epic/core/api/")
            }
            if (runtimeEntries.isNotEmpty()) {
                throw GradleException(
                    "The EpicAI-Core API artifact carries runtime classes:\n" +
                        runtimeEntries.sorted().joinToString("\n")
                )
            }
            if (archive.getEntry("ai/epic/core/api/EpicAiCoreApi.class") == null) {
                throw GradleException("The API artifact has no EpicAiCoreApi.class.")
            }
            if (archive.getEntry("plugin.yml") != null) {
                throw GradleException("The API artifact must not be a deployable Paper plugin.")
            }
        }
        ZipFile(pluginJar.get().asFile).use { archive ->
            val bundled = archive.entries().asSequence()
                .map { it.name }.filter { it.startsWith("ai/epic/core/") }.toList()
            if (bundled.isNotEmpty()) {
                throw GradleException(
                    "The Possession jar bundles EpicAI-Core classes:\n" +
                        bundled.sorted().joinToString("\n")
                )
            }
        }
    }
}

val verifyPaperBoundary = tasks.register("verifyPaperBoundary") {
    group = "verification"
    description = "Proves only the bootstrap package ai.epic.possession.paper references Paper."
    // Locals only: a task action may not capture the build script under the configuration cache.
    val root = layout.projectDirectory.asFile
    val bootstrap = "src/main/java/ai/epic/possession/paper/"
    val sources = fileTree(root) {
        include("src/**/*.java")
        exclude("**/build/**")
    }
    inputs.files(sources)
    doLast {
        val paperReference = Regex(
            """\b(?:org\.bukkit|org\.spigotmc|io\.papermc|com\.destroystokyo|net\.kyori|net\.md_5|co\.aikar|com\.mojang)\b"""
        )
        val forbiddenReferences = sources.files
            .filter { !it.relativeTo(root).invariantSeparatorsPath.startsWith(bootstrap) }
            .flatMap { source ->
                paperReference.findAll(source.readText())
                    .map { "${source.relativeTo(root)}: ${it.value}" }.toList()
            }
        if (forbiddenReferences.isNotEmpty()) {
            throw GradleException(
                "Only $bootstrap may reference Paper:\n" +
                    forbiddenReferences.sorted().joinToString("\n")
            )
        }
    }
}

tasks.check {
    dependsOn(verifyEpicAiCoreApiBoundary, verifyPaperBoundary)
}

tasks.assemble {
    dependsOn(verifyEpicAiCoreApiBoundary, verifyPaperBoundary)
}
