import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

abstract class DownloadPinnedFile : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val expectedSha256: Property<String>
    @get:Input abstract val fileName: Property<String>
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun download() {
        val dir = outputDir.get().asFile
        dir.mkdirs()
        val target = File(dir, fileName.get())
        val expected = expectedSha256.get()
        if (target.isFile && sha256(target) == expected) return
        val temp = File(dir, fileName.get() + ".part")
        var current = URI(url.get())
        var redirects = 0
        while (redirects <= 5) {
            val connection = current.toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 30_000
            connection.readTimeout = 180_000
            connection.setRequestProperty("User-Agent", "Atlas-Android-Build")
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                    ?: error("Redirect without Location for " + url.get())
                current = current.resolve(location)
                connection.disconnect()
                redirects++
                continue
            }
            if (code !in 200..299) error("Download failed HTTP " + code + " for " + url.get())
            connection.inputStream.use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            connection.disconnect()
            val actual = sha256(temp)
            if (!actual.equals(expected, ignoreCase = true)) {
                temp.delete()
                error("Checksum mismatch for " + fileName.get() + ": " + actual)
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            return
        }
        error("Too many redirects downloading " + url.get())
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}

val sherpaAarDir = layout.buildDirectory.dir("third-party/sherpa")
val downloadSherpaAar = tasks.register<DownloadPinnedFile>("downloadSherpaAar") {
    url.set("https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar")
    expectedSha256.set("1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc")
    fileName.set("sherpa-onnx-2.0.4.aar")
    outputDir.set(sherpaAarDir)
}

val whisperAssetsDir = layout.buildDirectory.dir("generated/whisper-assets")
val downloadWhisperModel = tasks.register<DownloadPinnedFile>("downloadWhisperModel") {
    url.set("https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-tiny-q5_1.bin")
    expectedSha256.set("818710568da3ca15689e31a743197b520007872ff9576237bda97bd1b469c3d7")
    fileName.set("whisper-tiny-q5_1.bin")
    outputDir.set(whisperAssetsDir)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties: Map<String, String> = if (keystorePropertiesFile.exists()) {
    keystorePropertiesFile.readLines()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
        .associate { line ->
            val parts = line.split("=", limit = 2)
            parts[0].trim() to parts[1].trim()
        }
} else {
    emptyMap()
}
val hasReleaseKeystore = keystorePropertiesFile.exists()

android {
    namespace = "com.aistudio.atlas"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.aistudio.atlas.agent"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(requireNotNull(keystoreProperties["storeFile"]) { "keystore.properties is missing storeFile" })
                storePassword = requireNotNull(keystoreProperties["storePassword"]) { "keystore.properties is missing storePassword" }
                keyAlias = requireNotNull(keystoreProperties["keyAlias"]) { "keystore.properties is missing keyAlias" }
                keyPassword = requireNotNull(keystoreProperties["keyPassword"]) { "keystore.properties is missing keyPassword" }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName(if (hasReleaseKeystore) "release" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    androidResources {
        noCompress += "bin"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(downloadWhisperModel, DownloadPinnedFile::outputDir)
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.commons.compress)
    implementation(files(sherpaAarDir.map { it.file("sherpa-onnx-2.0.4.aar") }).builtBy(downloadSherpaAar))

    testImplementation(libs.junit)
}
