plugins {
    id("com.android.application") version "8.9.2"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
}
android {
    namespace = "de.roeber.lh2gpx"
    compileSdk = 36
    defaultConfig {
        applicationId = "de.roeber.lh2gpx"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 0) + 100
        versionName = "1.4.0"
    }
    buildFeatures { compose = true; buildConfig = true }
    // Without a fixed key every build is signed differently and Android refuses the update.
    // Uninstalling instead would delete the recordings on the phone.
    val keystore = System.getenv("LH2GPX_KEYSTORE")?.let(::file)?.takeIf { it.isFile }
    if (keystore != null) signingConfigs.getByName("debug") {
        storeFile = keystore
        storePassword = System.getenv("LH2GPX_KEYSTORE_PASSWORD")
        keyAlias = "lh2gpx"
        keyPassword = System.getenv("LH2GPX_KEYSTORE_PASSWORD")
    }
    // Optimised build: starts faster and is much smaller. Same key as before, so it updates an installed app.
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    defaultConfig {
        // Phones use ARM; x86_64 is only for the emulator in the automatic check.
        ndk { abiFilters += if (System.getenv("EMULATOR") == null) listOf("arm64-v8a", "armeabi-v7a") else listOf("x86_64") }
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Maven Central often refuses the large Android jars for the tests (429); this is Google's copy of it.
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.id", "google-maven-central")
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    // Live Updates of Android 16 in the status bar.
    implementation("androidx.core:core:1.17.0")
    implementation("androidx.work:work-runtime:2.10.5")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("androidx.core:core-location-altitude:1.0.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.security:security-crypto:1.1.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // The OpenGL build runs on more phones than the default one with Vulkan.
    implementation("org.maplibre.gl:android-sdk-opengl:13.9.0")
    testImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
