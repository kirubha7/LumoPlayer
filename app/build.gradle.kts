import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
}

android {
    namespace = "com.pettagam.player"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.pettagam.player"
        minSdk = 26
        targetSdk = 36
        versionCode = 18
        versionName = "2.0.2"
    }

    // One APK per processor type keeps downloads small (yt-dlp bundles Python for each),
    // plus a universal APK that works on every phone.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            isUniversalApk = true
        }
    }

    packaging {
        // yt-dlp's runtime is unpacked from the native-library folder at first launch.
        jniLibs {
            useLegacyPackaging = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

// Media3 and the FFmpeg decoder library are released as a matched pair:
// nextlib "1.11.1-0.19.0" is built against Media3 1.11.1. Upgrade both together.
val media3Version = "1.11.1"

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")

    // Software (FFmpeg) audio/video decoders for formats the phone's hardware can't play.
    implementation("io.github.anilbeesetti:nextlib-media3ext:$media3Version-0.19.0")

    // Video downloader: yt-dlp with its own Python and FFmpeg (for joining video and audio).
    implementation("io.github.junkfood02.youtubedl-android:library:0.17.3")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.17.3")
    // aria2c: splits big files into several parts downloaded at the same time.
    implementation("io.github.junkfood02.youtubedl-android:aria2c:0.17.3")
    // Same Jackson the downloader library already bundles; used to read yt-dlp's per-quality picks.
    implementation("com.fasterxml.jackson.core:jackson-databind:2.11.1")
}
