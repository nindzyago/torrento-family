import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.nindzyago.torrentofamily"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    // the same one as in rust/build-android.sh
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "io.github.nindzyago.torrentofamily"
        minSdk = 28
        targetSdk = 36
        versionCode = 13
        versionName = "0.10.0"
        // the server of ideas/, see PRIVACY.md; empty, as in every build but those of GitHub: no button for ideas
        val ideasUrl = providers.gradleProperty("ideasUrl").orElse(providers.environmentVariable("IDEAS_URL")).getOrElse("")
        buildConfigField("String", "IDEAS_URL", "\"$ideasUrl\"")
        // the core is built for these two only; the FFmpeg decoder would bring x86 along
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }

    // The key of the releases is known to release.yml only, see there. Without it every build is a trial one: it has a suffix
    // in its id, is installed beside the released app and does not touch its login.
    val storePath = System.getenv("RELEASE_STORE_FILE")
    signingConfigs {
        if (storePath != null) create("release") {
            storeFile = file(storePath)
            storePassword = System.getenv("RELEASE_STORE_PASSWORD")
            keyAlias = System.getenv("RELEASE_KEY_ALIAS")
            keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            // the key can be changed later without losing the data of the app
            enableV3Signing = true
        }
    }
    val suffix = providers.gradleProperty("idSuffix").orNull?.ifEmpty { null } ?: ".debug"
    buildTypes {
        debug { applicationIdSuffix = suffix }
        // for the box: a debug build runs several times slower
        release {
            if (storePath == null) applicationIdSuffix = suffix
            signingConfig = signingConfigs.getByName(if (storePath == null) "debug" else "release")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    lint { checkReleaseBuilds = false }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // android.util.Log and friends answer with defaults, so that logic which logs can be tested without a device
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.ui.ExperimentalComposeUiApi",
            "androidx.tv.material3.ExperimentalTvMaterial3Api",
            "kotlinx.coroutines.ExperimentalCoroutinesApi",
            "kotlinx.coroutines.FlowPreview",
        )
    }
}

tasks.withType<Test>().configureEach {
    testLogging {
        events("failed", "skipped")
        exceptionFormat = TestExceptionFormat.FULL
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-datasource:1.11.1")
    implementation("androidx.media3:media3-extractor:1.11.1")
    // FFmpeg audio decoders (AC3 of camcorders and DVDs, DTS…): many TV boxes have no decoder for them and play such files silently.
    // GPL-3.0, see README.md
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")

    testImplementation("junit:junit:4.13.2")
    // android.jar has org.json only as stubs; unit tests need the real thing
    testImplementation("org.json:json:20250517")
}
