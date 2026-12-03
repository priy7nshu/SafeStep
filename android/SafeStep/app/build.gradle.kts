import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val mini = (findProperty("mini") as String?) == "true"

android {
    namespace = "com.safestep.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.safestep.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 15
        versionName = "1.5-purple"

        // Phones only. The old build carried x86 and x86_64 machine code for
        // emulators and desktop test machines, which was over half the file
        // and is never used on a real phone.
        // -Pmini=true also drops the older 32-bit phone code, for the smallest
        // possible file.
        ndk {
            abiFilters += if (mini) listOf("arm64-v8a") else listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // ------------------------------------------------------------------
    //  Signing
    // ------------------------------------------------------------------
    //  The release key is deliberately NOT part of this repository.
    //  The original project kept safestep-release.jks in the project root and
    //  its password in this file, so anyone who cloned it could sign an update
    //  that phones would install over the real app. That is not safe to share.
    //
    //  To make a signed release build, create android/keystore.properties
    //  (git-ignored, never committed) with these four lines:
    //
    //      storeFile=safestep-release.jks
    //      storePassword=your-own-password
    //      keyAlias=safestep
    //      keyPassword=your-own-password
    //
    //  and put your own .jks next to it. The same four values can be given
    //  as environment variables (SAFESTEP_STORE_FILE,
    //  SAFESTEP_STORE_PASSWORD, SAFESTEP_KEY_ALIAS, SAFESTEP_KEY_PASSWORD)
    //  for CI.
    //
    //  If there is no key, `assembleRelease` still builds an unsigned APK
    //  (app-release-unsigned.apk). `assembleDebug` needs no key at all.
    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = Properties().apply {
        if (keystorePropsFile.exists()) {
            keystorePropsFile.inputStream().use { load(it) }
        }
    }

    fun keystoreValue(name: String, envName: String): String? =
        keystoreProps.getProperty(name)?.takeIf { it.isNotBlank() }
            ?: System.getenv(envName)?.takeIf { it.isNotBlank() }

    val storeFileProp = keystoreValue("storeFile", "SAFESTEP_STORE_FILE")

    signingConfigs {
        create("release") {
            if (storeFileProp != null) {
                storeFile = rootProject.file(storeFileProp)
                storePassword = keystoreValue("storePassword", "SAFESTEP_STORE_PASSWORD")
                keyAlias = keystoreValue("keyAlias", "SAFESTEP_KEY_ALIAS")
                keyPassword = keystoreValue("keyPassword", "SAFESTEP_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // -Pmini=true also strips code the app never calls.
            isMinifyEnabled = mini
            // Only sign when a key is actually configured, otherwise build
            // unsigned instead of failing on a missing file.
            if (storeFileProp != null) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    // The object detector is loaded straight from assets, so the model file
    // must NOT be compressed inside the APK.
    androidResources {
        noCompress += "tflite"
    }

    packaging {
        resources {
            excludes += listOf("META-INF/AL2.0", "META-INF/LGPL2.1")
        }
    }
}

// CameraX reads the camera. TensorFlow Lite is the small on-phone brain that
// recognises people, cars, bikes and animals without any internet.
// Nothing else is needed: the Google AI part is plain HTTPS.
dependencies {
    implementation("androidx.lifecycle:lifecycle-service:2.7.0")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("org.tensorflow:tensorflow-lite-task-vision:0.4.4")
}
