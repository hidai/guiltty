import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
}

// Shown in the app for debug builds, so we can tell which build is installed.
val gitRev = providers.exec { commandLine("git", "describe", "--always", "--dirty") }
    .standardOutput.asText.get().trim()
val buildStamp = "$gitRev-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMdd.HHmm"))

// The upload key for Google Play. Set these in ~/.gradle/gradle.properties, never in this
// repository. Without them, release builds are not signed.
val uploadStoreFile = providers.gradleProperty("guilttyUploadStoreFile").orNull

android {
    namespace = "jp.nmn.guiltty"
    compileSdk = 36
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "jp.nmn.guiltty"
        minSdk = 33
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        if (uploadStoreFile != null) {
            create("upload") {
                storeFile = file(uploadStoreFile)
                storePassword = providers.gradleProperty("guilttyUploadStorePassword").get()
                keyAlias = providers.gradleProperty("guilttyUploadKeyAlias").get()
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "-$buildStamp"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("upload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.getByName("main").jniLibs.directories.add(
        layout.buildDirectory.dir("rustJniLibs").get().asFile.path
    )
}

// Builds core/ (Rust) for Android with cargo-ndk. The Rust code is always built in release
// mode, because a debug build of the parser is too slow to judge the terminal speed.
val rustAbis = listOf("arm64-v8a", "x86_64")
val cargoBuild = tasks.register<Exec>("cargoBuild") {
    val core = rootProject.file("core")
    val out = layout.buildDirectory.dir("rustJniLibs").get().asFile
    workingDir = core
    val ndkDir = androidComponents.sdkComponents.ndkDirectory
    doFirst {
        // Remove libraries left from older builds, such as one with an old crate name.
        out.deleteRecursively()
        environment("ANDROID_NDK_HOME", ndkDir.get().asFile.absolutePath)
    }
    commandLine(
        listOf("cargo", "ndk", "--platform", "33", "-o", out.absolutePath) +
            rustAbis.flatMap { listOf("-t", it) } +
            listOf("build", "--release")
    )
    inputs.dir(core.resolve("src"))
    inputs.files(core.resolve("Cargo.toml"), core.resolve("Cargo.lock"))
    outputs.dir(out)
}
tasks.named("preBuild") { dependsOn(cargoBuild) }
