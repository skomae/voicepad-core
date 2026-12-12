import java.net.URI
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// llama.cpp source, fetched once and kept out of git. The files in hexagon/ were built
// from this exact version: rebuild them (hexagon/rebuild.sh) whenever it changes.
val llamaCppVersion = "1.0.0"
val llamaCppDir = layout.projectDirectory.dir("cpp/llama.cpp")

val downloadLlamaCpp by tasks.registering {
    description = "Downloads the llama.cpp source."
    val marker = llamaCppDir.file(".complete")
    outputs.file(marker)
    onlyIf { !marker.asFile.exists() }
    doLast {
        val url = "https://github.com/ggml-org/llama.cpp/archive/refs/tags/v$llamaCppVersion.tar.gz"
        logger.lifecycle("Downloading $url")
        llamaCppDir.asFile.mkdirs()
        val tmp = File(llamaCppDir.asFile, "llama.cpp.tar.gz")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val tar = ProcessBuilder(
            "tar", "-xzf", tmp.absolutePath, "-C", llamaCppDir.asFile.absolutePath, "--strip-components=1",
        ).inheritIO().start()
        check(tar.waitFor() == 0) { "Extracting llama.cpp failed." }
        tmp.delete()
        marker.asFile.writeText(llamaCppVersion)
    }
}
tasks.matching { it.name == "preBuild" || it.name.startsWith("configureCMake") }.configureEach { dependsOn(downloadLlamaCpp) }

android {
    namespace = "com.voicepad.engine"
    compileSdk = 36
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DBUILD_SHARED_LIBS=ON",
                    "-DLLAMA_BUILD_APP=OFF",
                    "-DLLAMA_BUILD_COMMON=ON",
                    // Audio input for llama.cpp models: Qwen3-ASR on the NPU.
                    "-DLLAMA_BUILD_MTMD=ON",
                    "-DLLAMA_OPENSSL=OFF",
                    "-DGGML_NATIVE=OFF",
                    "-DGGML_BACKEND_DL=ON",
                    "-DGGML_CPU_ALL_VARIANTS=ON",
                    "-DGGML_LLAMAFILE=OFF",
                    "-DLLAMA_CPP_DIR=${llamaCppDir.asFile.absolutePath}",
                )
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Qualcomm Hexagon NPU backend, prebuilt (see hexagon/README.md).
    sourceSets["main"].jniLibs.srcDir("hexagon")

    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// No dependencies besides Kotlin itself: apps take the AAR as a plain file, which
// carries no list of what else it needs.
dependencies {
    testImplementation("junit:junit:4.13.2")
}
