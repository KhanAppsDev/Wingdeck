import java.security.MessageDigest

plugins {
    id("com.android.application")
}

// Fingerprint of everything that changes the app. It's baked into versionName so the PC
// script can ask the phone "do you already have this exact build?" and skip build/install.
// tools/wingdeck.py computes the same value (sha1 over these files, sorted by path).
val sourceFingerprint: String = run {
    val md = MessageDigest.getInstance("SHA-1")
    val files = fileTree("src").files + file("build.gradle.kts") + file("proguard-rules.pro")
    files.filter { it.isFile }
        .sortedBy { it.relativeTo(projectDir).invariantSeparatorsPath }
        .forEach { md.update(it.readBytes()) }
    md.digest().joinToString("") { b -> "%02x".format(b) }.take(8)
}

android {
    namespace = "com.wingdeck"
    compileSdk = 36       // matches what a fresh Android Studio installs

    defaultConfig {
        applicationId = "com.wingdeck"
        minSdk = 29          // LG Wing shipped on Android 10
        targetSdk = 30       // older target keeps background/broadcast rules simple for a sideloaded tool
        versionCode = 1
        versionName = "0.1.0+$sourceFingerprint"
    }

    buildTypes {
        debug {
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sideload-only build: sign release with the local debug key so `adb install` works.
            // Swap for your own keystore if you ever distribute it.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    // Sideloaded personal tool, never published to Play: don't fail release builds over the old targetSdk.
    lint { disable += "ExpiredTargetSdkVersion" }
}

// Deliberately no dependencies: framework Views only, no AndroidX, no Compose.
dependencies {}
