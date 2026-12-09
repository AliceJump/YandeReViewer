import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("kotlin-parcelize")
}

val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    localProperties.load(localPropertiesFile.inputStream())
}

val rawAppVersionName = (project.findProperty("appVersionName") as? String)?.trim().orEmpty().ifEmpty { "1.0.0-local" }

fun computeDynamicVersionCode(version: String): Int {
    val clean = version.removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')
    val rawParts = clean.split('.')
    val firstNum = rawParts.firstOrNull()?.toIntOrNull() ?: return 1_000_058
    val major = firstNum.coerceAtLeast(0)
    val minor = rawParts.getOrElse(1) { "0" }.toIntOrNull()?.coerceIn(0, 999) ?: 0
    val patch = rawParts.getOrElse(2) { "0" }.toIntOrNull()?.coerceIn(0, 999) ?: 0
    return (major * 1_000_000 + minor * 1_000 + patch).coerceAtLeast(1)
}

val storeFilePath = System.getenv("SIGNING_KEY_STORE_PATH") ?: localProperties.getProperty("signing.keystore.path")
val storePasswordVal = System.getenv("SIGNING_STORE_PASSWORD") ?: localProperties.getProperty("signing.store.password")
val keyAliasVal = System.getenv("SIGNING_KEY_ALIAS") ?: localProperties.getProperty("signing.key.alias")
val keyPasswordVal = System.getenv("SIGNING_KEY_PASSWORD") ?: localProperties.getProperty("signing.key.password")
val hasReleaseSigning = !storeFilePath.isNullOrBlank() &&
    !storePasswordVal.isNullOrBlank() &&
    !keyAliasVal.isNullOrBlank() &&
    !keyPasswordVal.isNullOrBlank() &&
    file(storeFilePath).exists()

android {
    namespace = "com.alicejump.yandeviewer"
    compileSdk = 36

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = file(storeFilePath!!)
                storePassword = storePasswordVal
                keyAlias = keyAliasVal
                keyPassword = keyPasswordVal
            }
        }
    }

    defaultConfig {
        applicationId = "com.alicejump.yandeviewer"
        minSdk = 24
        targetSdk = 36
        versionCode = computeDynamicVersionCode(rawAppVersionName)
        versionName = rawAppVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    // Core & UI
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("com.google.android.material:material:1.13.0-alpha02")
    implementation("androidx.recyclerview:recyclerview:1.3.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation(libs.androidx.activity.compose)

    // Lifecycle, ViewModel, Coroutines
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Paging3
    implementation("androidx.paging:paging-runtime-ktx:3.2.0")
    implementation("androidx.paging:paging-compose:3.3.0")

    // Networking
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")

    // Image Loading
    implementation("io.coil-kt:coil:2.7.0")
    implementation("io.coil-kt:coil-compose:2.7.0")

    // PhotoView for Image Zoom
    implementation(libs.photoview)
    implementation("io.coil-kt:coil-gif:2.7.0")
    // Jetpack Compose (using BOM for version alignment)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation("androidx.compose.material:material:1.6.8")
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    // Testing
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
