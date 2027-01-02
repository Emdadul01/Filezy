plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

// 3.11 still supports 32-bit (armeabi-v7a)
chaquopy { defaultConfig { version = "3.11" } }

android {
    namespace = "com.filezy.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.filezy.app"
        minSdk = 26
        targetSdk = 34
        // GitHub workflows (.github/actions/setup-filezy) set these from CHANGES.md and the clock, the same way in
        // CI, Build Filezy and Make Release, so any newer build installs over an older one. Fallbacks are for local builds.
        versionCode = System.getenv("FILEZY_VERSION_CODE")?.toIntOrNull()
            ?: (System.currentTimeMillis() / 60000L).toInt()
        versionName = System.getenv("FILEZY_VERSION_NAME") ?: "1.6-dev4"
        // real phones only: leaving out the x86 emulator libraries keeps the APK much smaller
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // The signing key is NOT in the repository. The workflows decode it from GitHub Secrets and pass these variables.
    // Without them (local build, pull request from a fork) a normal debug key is used.
    val keystore = System.getenv("FILEZY_KEYSTORE")
    // Safety lock: on GitHub Actions never fall back to a random debug key (pull requests are the only exception).
    if (keystore == null && System.getenv("GITHUB_ACTIONS") == "true" && System.getenv("GITHUB_EVENT_NAME") != "pull_request") {
        throw GradleException("Signing key missing: check the workflow files and the KEYSTORE_B64 / KEYSTORE_PASSWORD secrets")
    }
    signingConfigs {
        if (keystore != null) create("fixed") {
            storeFile = file(keystore)
            storePassword = System.getenv("FILEZY_STORE_PASSWORD")
            keyAlias = "filezy"
            keyPassword = System.getenv("FILEZY_STORE_PASSWORD")
        }
    }

    buildTypes {
        val signer = signingConfigs.getByName(if (keystore != null) "fixed" else "debug")
        debug {
            // CI builds are debug builds; not debuggable = much faster app start
            isDebuggable = false
            signingConfig = signer
        }
        release {
            isMinifyEnabled = false
            signingConfig = signer
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        // more than one library brings its own copy of the C++ runtime: keep one
        jniLibs { pickFirsts += "**/libc++_shared.so" }
        resources {
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
                "META-INF/versions/**",
                "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "META-INF/eclipse.inf",
                "plugin.properties", "about.html"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.viewpager2:viewpager2:1.0.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // Archive support
    implementation("net.lingala.zip4j:zip4j:2.11.5")            // ZIP (AES password)
    implementation("org.apache.commons:commons-compress:1.26.2") // 7z, tar, gz, bz2, xz
    implementation("org.tukaani:xz:1.9")
    implementation("com.github.junrar:junrar:7.5.5")            // RAR (v4) extract
    implementation("com.github.omicronapps:7-Zip-JBinding-4Android:Release-16.02-2.02") // RAR5

    // Git clone (https). 5.13.x is the last JGit line that runs on Android without Java 11 APIs.
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r")

    // Video / audio converter: FFmpeg, LGPL build (arm64 only for 64-bit phones)
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-full:6.0.3")
    implementation("com.arthenica:smart-exception-java:0.2.1")

    // APK signer
    implementation("com.android.tools.build:apksig:8.5.2")

    // FTP, SFTP, PDF
    implementation("commons-net:commons-net:3.11.1")
    implementation("org.apache.ftpserver:ftpserver-core:1.2.0")
    implementation("org.luaj:luaj-jse:3.0.1")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.7.0")
    implementation("com.github.mwiede:jsch:0.2.21")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    // Thumbnails
    implementation("com.github.bumptech.glide:glide:4.16.0")
}
