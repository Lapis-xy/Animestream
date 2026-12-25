import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localPropsFile = rootProject.file("local.properties")
val localProps = Properties().apply {
    if (localPropsFile.exists()) localPropsFile.inputStream().use { load(it) }
}

fun buildConfigString(name: String, defaultValue: String = ""): String {
    val raw = (project.findProperty(name) as String?)?.trim()
        ?: localProps.getProperty(name)?.trim()
        ?: defaultValue
    return "\"${raw.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}


// Optional release signing: copy signing/keystore.example.properties to
// signing/keystore.properties and point storeFile to your keystore (path relative to the
// repository root). Without that file the release build stays unsigned and debug builds
// keep using the standard debug key.
val keystorePropsFile = rootProject.file("signing/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
val hasReleaseKey = keystorePropsFile.exists() &&
    !keystoreProps.getProperty("storeFile", "").isNullOrBlank()

android {
    namespace = "com.animestream.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.animestream.tv"
        minSdk = 22
        targetSdk = 35
        versionCode = 19
        versionName = "1.0.0"
        buildConfigField("String", "SYNC_BASE_URL", buildConfigString("animestream.syncBaseUrl"))
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_ID", buildConfigString("animestream.googleDriveClientId"))
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_SECRET", buildConfigString("animestream.googleDriveClientSecret"))
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            // Keep the same signature for debug and release when a release key exists, so a
            // debug build can be updated in place to the release APK without losing data.
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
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
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }
}

// Robolectric ships its own JVM Conscrypt; the Android AAR (native JNI) must stay out of
// unit-test classpaths or Robolectric's environment setup fails with UnsatisfiedLinkError.
configurations.configureEach {
    if (name.contains("UnitTest")) {
        exclude(group = "org.conscrypt", module = "conscrypt-android")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.conscrypt:conscrypt-android:2.5.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
