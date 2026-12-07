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
        // Bump versionCode for every APK people will install: Android only
        // accepts an update whose versionCode is higher than the installed one.
        versionCode = 16
        versionName = "1.6-purple"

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
    //  One shared key, committed in apk-secrets/, signs both debug and release
    //  builds. That is deliberate: the repository is private, and a single
    //  signature is what lets an APK built on any desktop install over the one
    //  already on the phone. Different keys cause the Android installer to
    //  refuse the update ("App not installed").
    //
    //  Do not reuse this key for a public Play Store release: anybody who can
    //  read the repository could sign an update. Make a fresh key for that.
    //
    //  The same four values can also be supplied as environment variables
    //  (SAFESTEP_STORE_FILE, SAFESTEP_STORE_PASSWORD, SAFESTEP_KEY_ALIAS,
    //  SAFESTEP_KEY_PASSWORD) for CI.
    val sharedKeystoreFile = rootProject.file("../../apk-secrets/keystore.properties")
    val legacyKeystoreFile = rootProject.file("keystore.properties")
    val keystorePropsFile = when {
        sharedKeystoreFile.exists() -> sharedKeystoreFile
        legacyKeystoreFile.exists() -> legacyKeystoreFile
        else -> null
    }
    val keystoreProps = Properties().apply {
        keystorePropsFile?.inputStream()?.use { load(it) }
    }

    fun keystoreValue(name: String, envName: String): String? =
        keystoreProps.getProperty(name)?.takeIf { it.isNotBlank() }
            ?: System.getenv(envName)?.takeIf { it.isNotBlank() }

    val storeFileProp = keystoreValue("storeFile", "SAFESTEP_STORE_FILE")

    signingConfigs {
        create("shared") {
            if (storeFileProp != null) {
                storeFile = rootProject.file(storeFileProp)
                storePassword = keystoreValue("storePassword", "SAFESTEP_STORE_PASSWORD")
                keyAlias = keystoreValue("keyAlias", "SAFESTEP_KEY_ALIAS")
                keyPassword = keystoreValue("keyPassword", "SAFESTEP_KEY_PASSWORD")
            }
        }
    }

    val sharedKeyReady = storeFileProp != null &&
        signingConfigs.getByName("shared").storeFile?.exists() == true

    buildTypes {
        debug {
            // The same shared key as release, so debug updates replace debug
            // builds made on other machines without an uninstall.
            if (sharedKeyReady) signingConfig = signingConfigs.getByName("shared")
        }
        release {
            // -Pmini=true also strips code the app never calls.
            isMinifyEnabled = mini
            // Sign when the shared key is present; otherwise build unsigned
            // instead of failing on a missing file.
            if (sharedKeyReady) signingConfig = signingConfigs.getByName("shared")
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
