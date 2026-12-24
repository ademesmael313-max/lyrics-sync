plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.lyricssync.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lyricssync.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 72
        versionName = "3.33.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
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

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
    }
}

// Intentionally no dependencies: the app is built only on the Android framework,
// which keeps the APK tiny and Gradle sync fast even on a slow connection.
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")

    // JVM-only: the unit tests (LRC rules, queue rules, artwork and lyric-lookup
    // rules) run on the desktop JVM, never shipped in the APK.
    testImplementation("junit:junit:4.13.2")
}
