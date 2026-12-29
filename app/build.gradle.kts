plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.megalan.android"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.megalan.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 33
        versionName = "0.33"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // Every build (debug and release) is signed with the same key, so a new version installs over the old one and keeps its
    // data. Without this, each GitHub build got a fresh random debug key and Android only accepted it after uninstalling.
    // The key is in the repository on purpose (this is a private-network app installed by hand); a release build can still
    // use its own key through the MEGALAN_* environment variables (see .github/workflows/release.yml).
    signingConfigs {
        create("stable") {
            storeFile = file("megalan-sideload.jks")
            storePassword = "megalan-sideload"
            keyAlias = "megalan"
            keyPassword = "megalan-sideload"
        }
        val external = System.getenv("MEGALAN_KEYSTORE")
        if (external != null) create("release") {
            storeFile = File(external)
            storePassword = System.getenv("MEGALAN_STORE_PASSWORD")
            keyAlias = System.getenv("MEGALAN_KEY_ALIAS")
            keyPassword = System.getenv("MEGALAN_KEY_PASSWORD")
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("stable")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("stable")
        }
    }
    packaging { resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
