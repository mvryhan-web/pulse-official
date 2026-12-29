plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signingPath = System.getenv("PULSE_KEYSTORE_PATH") ?: project.findProperty("PULSE_KEYSTORE_PATH")?.toString()
val signingStorePassword = System.getenv("PULSE_KEYSTORE_PASSWORD") ?: project.findProperty("PULSE_KEYSTORE_PASSWORD")?.toString()
val signingKeyAlias = System.getenv("PULSE_KEY_ALIAS") ?: project.findProperty("PULSE_KEY_ALIAS")?.toString()
val signingKeyPassword = System.getenv("PULSE_KEY_PASSWORD") ?: project.findProperty("PULSE_KEY_PASSWORD")?.toString()
val hasReleaseSigning = !signingPath.isNullOrBlank() && !signingStorePassword.isNullOrBlank() && !signingKeyAlias.isNullOrBlank() && !signingKeyPassword.isNullOrBlank()

android {
    namespace = "app.deepsyq.pulse"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.deepsyq.pulse"
        minSdk = 24
        targetSdk = 35
        versionCode = 200
        versionName = "2.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "PULSE_ORIGIN", "\"https://pulse.deepsyq.app\"")
    }

    buildFeatures {
        buildConfig = true
        viewBinding = true
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(signingPath!!)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Native AndroidX Media3 / ExoPlayer + MediaSessionService for real background audio & lock-screen controls
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-session:1.5.0")
    implementation("androidx.media3:media3-common:1.5.0")
    implementation("androidx.media3:media3-ui:1.5.0")

    testImplementation("junit:junit:4.13.2")
}
