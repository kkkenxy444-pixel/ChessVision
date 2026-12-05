import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.chessvision.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.chessvision.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.onnxruntime.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.androidx.ui.tooling)
}

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val fetchStockfishArm64 by tasks.registering {
    val stockfishUrl = "https://github.com/official-stockfish/Stockfish/releases/download/sf_19/stockfish-android-arm64-universal.tar.gz"
    val expectedArchiveSha256 = "ebb24051aa4a222b4daaf049b882ecf1163d370c128fe02316602643f4d5e426"
    val expectedBinarySha256 = "ffd8fc2004d3d19f9fdab95d84c92709aea92e8d3af405eda0b281b23cf1daf8"

    val cacheDir = layout.buildDirectory.dir("stockfish-cache").get().asFile
    val archiveFile = File(cacheDir, "stockfish-android-arm64-universal.tar.gz")
    val targetFile = file("src/main/jniLibs/arm64-v8a/libstockfish.so")

    outputs.file(targetFile)

    doLast {
        if (targetFile.exists() && sha256Hex(targetFile) == expectedBinarySha256) {
            targetFile.setExecutable(true)
            return@doLast
        }

        cacheDir.mkdirs()
        if (!archiveFile.exists() || sha256Hex(archiveFile) != expectedArchiveSha256) {
            logger.lifecycle("Downloading official Stockfish 19 Android ARM64 release...")
            URI(stockfishUrl).toURL().openStream().use { input ->
                archiveFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            val actualArchiveSha = sha256Hex(archiveFile)
            check(actualArchiveSha == expectedArchiveSha256) {
                "Stockfish archive SHA-256 mismatch: expected $expectedArchiveSha256, got $actualArchiveSha"
            }
        }

        targetFile.parentFile.mkdirs()
        val matched = tarTree(resources.gzip(archiveFile)).matching {
            include("stockfish/stockfish-android-arm64-universal")
        }.files.singleOrNull() ?: error("Stockfish binary not found in archive")

        matched.copyTo(targetFile, overwrite = true)
        val actualBinarySha = sha256Hex(targetFile)
        check(actualBinarySha == expectedBinarySha256) {
            "Stockfish binary SHA-256 mismatch: expected $expectedBinarySha256, got $actualBinarySha"
        }
        targetFile.setExecutable(true)
    }
}

tasks.named("preBuild") {
    dependsOn(fetchStockfishArm64)
}
