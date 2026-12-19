import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

// Release builds get their version from CI (see .github/workflows/release.yml):
//   ./gradlew assembleRelease -PappVersionName=1.2.3 -PappVersionCode=1020003
// Local builds without these fall back to a dev version.
val appVersionName = providers.gradleProperty("appVersionName").orElse("0.0.0-dev").get()
val appVersionCode = providers.gradleProperty("appVersionCode").map(String::toInt).orElse(1).get()

// Release signing: environment variables (CI) win over keystore.properties (local, gitignored).
// Without either, release builds fall back to the debug key so anyone can still build them.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use(::load)
}
fun signingValue(env: String, key: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProperties.getProperty(key)
val releaseStoreFile = signingValue("SIGNING_STORE_FILE", "storeFile")?.let(rootProject::file)?.takeIf { it.isFile }

android {
    namespace = "dev.yuuge7.gallery"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.yuuge7.gallery"
        // 30 is the floor for MediaStore trash/favorite/write requests.
        minSdk = 30
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = signingValue("SIGNING_STORE_PASSWORD", "storePassword")
                keyAlias = signingValue("SIGNING_KEY_ALIAS", "keyAlias")
                keyPassword = signingValue("SIGNING_KEY_PASSWORD", "keyPassword")
            }
        }
    }

    // ML Kit and LiteRT ship native code per ABI (about 30 MB each). Debug builds carry 64-bit ARM
    // plus x86_64 for the emulator; release builds only 64-bit ARM, unless built for the emulator:
    //   ./gradlew assembleRelease -PemulatorAbi
    val releaseAbis = if (providers.gradleProperty("emulatorAbi").isPresent) listOf("arm64-v8a", "x86_64")
    else listOf("arm64-v8a")

    buildTypes {
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            // Phones only: no ChromeOS/x86 users, and x86_64 would add ~30 MB.
            //noinspection ChromeOsAbiSupport
            ndk { abiFilters += releaseAbis }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // Memory-mapped by the interpreter, so it must be stored uncompressed.
        noCompress += "tflite"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // FaceGroupingReplay: -Pfaces.replay=<dir with a faces.bin exported from a device>.
        unitTests.all { test ->
            listOf("faces.replay", "faces.params", "faces.out", "faces.dim").forEach { key ->
                providers.gradleProperty(key).orNull?.let { test.systemProperty(key, it) }
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Exported Room schemas (committed): one JSON per database version, so migrations can be tested
// (app/src/androidTest, MigrationTest) against the exact tables each released version created.
room {
    schemaDirectory("$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "androidx.compose.animation.ExperimentalAnimationApi",
            "kotlinx.coroutines.FlowPreview",
            "kotlinx.coroutines.ExperimentalCoroutinesApi",
        )
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.exifinterface)

    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    // Video trim and mute, saved as a new file.
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    // Bundled on-device model: no download, no network.
    implementation(libs.mlkit.image.labeling)
    implementation(libs.mlkit.face.detection)
    // Bundled Latin text recognition: search finds words in photos (receipts, signs, screenshots).
    implementation(libs.mlkit.text.recognition)
    // Runs the bundled AdaFace IR-18 face-embedding model (assets/models).
    implementation(libs.litert)

    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.work.testing)
    constraints {
        // Lifecycle brings 1.7.3 into the app; room-testing (MigrationTest) needs 1.8.x. The test APK
        // runs on the app's copy, so the app must carry the newer one (same API, unused code is stripped).
        implementation(libs.kotlinx.serialization.core)
    }
}
