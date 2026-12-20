import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun readGitHeadShort(repoDir: File): String {
    return try {
        val gitDir = File(repoDir, ".git")
        val head = File(gitDir, "HEAD").takeIf { it.isFile }?.readText()?.trim() ?: return "unknown"
        val hash = if (head.startsWith("ref: ")) {
            val refFile = File(gitDir, head.removePrefix("ref: ").trim())
            if (refFile.isFile) refFile.readText().trim() else ""
        } else {
            head
        }
        if (hash.matches(Regex("[0-9a-fA-F]{7,40}"))) hash.take(7) else "unknown"
    } catch (_: Exception) {
        "unknown"
    }
}

fun gitShortCommitId(repoDir: File): String {
    return try {
        val process = ProcessBuilder("git", "rev-parse", "--short", "HEAD")
            .directory(repoDir)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        val exitCode = process.waitFor()
        if (exitCode == 0 && output.matches(Regex("[0-9a-fA-F]{4,40}"))) {
            output
        } else {
            readGitHeadShort(repoDir)
        }
    } catch (_: Exception) {
        readGitHeadShort(repoDir)
    }
}

val baseVersionName = "0.1.0"
val shortCommitId = gitShortCommitId(rootProject.projectDir)
val buildDate = LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd"))

val releaseKeystorePath = System.getenv("RELEASE_KEYSTORE_PATH")
val releaseKeystorePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("RELEASE_KEY_ALIAS")
val releaseKeyPassword = System.getenv("RELEASE_KEY_PASSWORD")
val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() &&
    !releaseKeystorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "io.github.zcteo.lynkwake"
    compileSdk = 36

    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("keystore/lynk-wake-debug.jks")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    defaultConfig {
        applicationId = "io.github.zcteo.lynkwake"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "${baseVersionName}_${shortCommitId}_${buildDate}"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "_debug"
        }
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}
