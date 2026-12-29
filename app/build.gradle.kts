plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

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
        versionName = System.getenv("FILEZY_VERSION_NAME") ?: "1.0"
    }

    // Fixed signing key (committed on purpose): every build is signed with the SAME key,
    // so a new APK updates the installed app without uninstalling it first.
    signingConfigs {
        getByName("debug") {
            storeFile = file("filezy-debug.keystore")
            storePassword = "android"
            keyAlias = "filezy"
            keyPassword = "android"
        }
        create("fixed") {
            storeFile = file("filezy-debug.keystore")
            storePassword = "android"
            keyAlias = "filezy"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            // CI builds are debug builds; not debuggable = much faster app start
            isDebuggable = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("fixed")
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

    // Thumbnails
    implementation("com.github.bumptech.glide:glide:4.16.0")
}
