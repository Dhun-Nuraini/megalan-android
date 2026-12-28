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
        versionCode = 29
        versionName = "0.29"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // A release build is signed with the key given in these environment variables (see .github/workflows/release.yml);
    // without them it falls back to the debug key so the build still works on a laptop.
    signingConfigs {
        val file = System.getenv("MEGALAN_KEYSTORE")
        if (file != null) create("release") {
            storeFile = File(file)
            storePassword = System.getenv("MEGALAN_STORE_PASSWORD")
            keyAlias = System.getenv("MEGALAN_KEY_ALIAS")
            keyPassword = System.getenv("MEGALAN_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
