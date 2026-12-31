import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType

plugins {
    kotlin("multiplatform") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
}

// -Pserver=ktor builds the Ktor program (src/ktor*) in place of the one with the hand-written HTTP server. It has a build directory
// of its own, so that the two do not replace each other's output.
val ktor = providers.gradleProperty("server").orNull == "ktor"
if (ktor) layout.buildDirectory = layout.projectDirectory.dir("build/ktor")

// Kotlin/Native has no resources, so the two files become string constants, the same way for every target.
val embedResources by tasks.registering(EmbedResources::class) {
    files.from("src/commonMain/resources/schema.sql", "src/commonMain/resources/openapi.yaml")
    version = providers.environmentVariable("VERSION").orElse("")
    revision = providers.environmentVariable("VCS_REVISION").orElse("")
    revisionTime = providers.environmentVariable("VCS_TIME").orElse("")
    modified = providers.environmentVariable("VCS_MODIFIED").orElse("false")
    output = layout.buildDirectory.dir("generated/embedded")
}

kotlin {
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }

    jvm {
        compilerOptions { jvmTarget = JvmTarget.JVM_25 }
    }
    linuxX64 {
        binaries.executable(listOf(NativeBuildType.RELEASE)) {
            baseName = "realworld-native"
            entryPoint = "conduit.main"
            // platform.posix links libcrypt.so.1 and others that this program does not use and new distributions do not have
            linkerOpts("--as-needed")
            // for the measurements: x86-64-v3 as native-image takes by default; the default of Kotlin/Native is the first level
            providers.environmentVariable("NATIVE_CPU").orNull?.takeIf { it.isNotEmpty() }?.let {
                freeCompilerArgs += "-Xoverride-konan-properties=targetCpu.linux_x64=$it"
            }
        }
        compilations["main"].cinterops.create("signals")
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(embedResources)
            dependencies {
                implementation("io.ktor:ktor-network:3.6.3")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
                implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.9.1")
                implementation("androidx.sqlite:sqlite-bundled:2.7.1")
                implementation("org.kotlincrypto.macs:hmac-sha2:0.8.0")
            }
        }
        commonTest.dependencies { implementation(kotlin("test")) }

        if (ktor) {
            commonMain {
                // Ktor's routing replaces Main.kt. The data classes, database, JWT, flags and log of the other files are used as they are.
                kotlin.exclude("conduit/Main.kt")
                kotlin.srcDir("src/ktor/kotlin")
                dependencies {
                    for (module in listOf("server-core", "server-content-negotiation", "server-status-pages", "server-auth", "server-cors",
                        "server-default-headers", "server-auto-head-response", "serialization-kotlinx-json")) {
                        implementation("io.ktor:ktor-$module:3.6.3")
                    }
                }
            }
            jvmMain {
                kotlin.srcDir("src/ktorJvm/kotlin")
                resources.srcDir("src/ktorJvm/resources")
                dependencies {
                    implementation("io.ktor:ktor-server-netty:3.6.3")
                    implementation("ch.qos.logback:logback-classic:1.5.38")
                }
            }
            linuxX64Main {
                kotlin.srcDir("src/ktorNative/kotlin")
                dependencies { implementation("io.ktor:ktor-server-cio:3.6.3") }
            }
            commonTest {
                kotlin.srcDir("src/ktorTest/kotlin")
                dependencies { implementation("io.ktor:ktor-server-test-host:3.6.3") }
            }
        }
    }
}

/** The runnable jar with all dependencies; input of native-image too. */
val fatJar by tasks.registering(Jar::class) {
    val main = kotlin.jvm().compilations["main"]
    archiveFileName = if (ktor) "realworld-ktor.jar" else "realworld.jar"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest.attributes("Main-Class" to "conduit.MainJvmKt", "Enable-Native-Access" to "ALL-UNNAMED")
    from(main.output.allOutputs)
    from({ main.runtimeDependencyFiles.filter { it.name.endsWith(".jar") }.map { zipTree(it) } })
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "META-INF/versions/9/module-info.class", "module-info.class")
    // the SQLite library of the platform that this jar runs on
    exclude("natives/osx*/**", "natives/windows*/**", "natives/linux_arm64/**")
    // and the same for the native libraries of Netty, which only the Ktor program has
    exclude("META-INF/native/*osx_*", "META-INF/native/*windows_*", "META-INF/native/*aarch_64*")
}

abstract class EmbedResources : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val files: ConfigurableFileCollection
    @get:Input abstract val version: Property<String>
    @get:Input abstract val revision: Property<String>
    @get:Input abstract val revisionTime: Property<String>
    @get:Input abstract val modified: Property<String>
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        fun literal(s: String) = buildString {
            append('"')
            for (c in s) when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '$' -> append("\\$")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(c)
            }
            append('"')
        }
        val source = buildString {
            appendLine("package conduit")
            appendLine()
            appendLine("internal object Embedded {")
            for (file in files.files.sortedBy { it.name }) {
                appendLine("    const val ${file.nameWithoutExtension.uppercase()}: String = ${literal(file.readText())}")
            }
            appendLine("    const val VERSION: String = ${literal(version.get())}")
            appendLine("    const val VCS_REVISION: String = ${literal(revision.get())}")
            appendLine("    const val VCS_TIME: String = ${literal(revisionTime.get())}")
            appendLine("    const val VCS_MODIFIED: Boolean = ${modified.get() == "true"}")
            appendLine("}")
        }
        output.get().asFile.resolve("conduit").apply { mkdirs() }.resolve("Embedded.kt").writeText(source)
    }
}
