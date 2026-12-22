plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A real release key, if this build was given one. Without it the release is debug-signed, so a fork, a pull
// request or a laptop with no secrets still builds something installable.
val keyPath = System.getenv("KEYSTORE_PATH")
val keyStoreFile = keyPath?.let { file(it) }?.takeIf { it.exists() }
val keyStorePass = System.getenv("KEYSTORE_PASSWORD")
val keyAliasName = System.getenv("KEY_ALIAS")
val keyPass = System.getenv("KEY_PASSWORD")
val realKey = keyStoreFile != null && !keyStorePass.isNullOrBlank() &&
    !keyAliasName.isNullOrBlank() && !keyPass.isNullOrBlank()

android {
    namespace = "com.ember.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ember.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 31
        versionName = "1.18.5"

        // The iPhone drop. Empty without the two variables, and the app says so instead of uploading.
        buildConfigField("String", "LINK_BASE", "\"${System.getenv("EMBER_LINK_BASE").orEmpty()}\"")
        buildConfigField("String", "UPLOAD_KEY", "\"${System.getenv("EMBER_UPLOAD_KEY").orEmpty()}\"")
    }

    signingConfigs {
        if (realKey) {
            create("release") {
                storeFile = keyStoreFile
                storePassword = keyStorePass
                keyAlias = keyAliasName
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The real key when CI has one, so updates install over each other; otherwise the debug key, so the
            // APK still installs on a machine that has no secrets.
            signingConfig = signingConfigs.getByName(if (realKey) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true          // the update check needs this build's own version
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    // The one dependency. Nearby Connections does the radio work (BLE discovery, then Wi-Fi Direct / hotspot
    // for speed). The tap decides *who*; this decides *how*. Needs Google Play services on the phone.
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    // QR for the iPhone link: pure Java, encode only.
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}
