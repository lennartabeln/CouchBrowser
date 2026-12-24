plugins {
    id("com.android.application")
}

val releaseVersionName: String? = providers.gradleProperty("versionName").orNull
val releaseVersionCode: Int? = providers.gradleProperty("versionCode").orNull?.toIntOrNull()

android {
    namespace = "de.couchbrowser.tv"
    // compileSdk 36 is intentional for Android TV 14 / Google TV 14.
    //noinspection GradleDependency
    compileSdk = 36

    defaultConfig {
        applicationId = "de.couchbrowser.tv"
        minSdk = 23
        targetSdk = 34
        versionCode = releaseVersionCode ?: 1
        versionName = releaseVersionName ?: "1.0.0"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_FILE")
            if (!keystorePath.isNullOrBlank() && file(keystorePath).isFile) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            } else {
                // Fallback for local/CI builds without release signing secrets.
                // Configure stable release signing for installable updates (see README).
                initWith(getByName("debug"))
            }
        }
    }

    buildFeatures {
        buildConfig = false
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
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

    lint {
        warningsAsErrors = true
        // Project policy: targetSdk 34 intentionally targets Android TV 14 / Google TV 14.
        disable += "OldTargetApi"
        // Gradle wrapper is kept compatible with the pinned AGP version.
        disable += "AndroidGradlePluginVersion"
    }
}

dependencies {
    // androidx.webkit 1.16.0+ requires minSdk 24; 1.15.0 is the latest for minSdk 23.
    //noinspection GradleDependency
    implementation("androidx.webkit:webkit:1.15.0")
    // Transitive runtime dependency of androidx.webkit; pin the supported version explicitly.
    // androidx.core 1.19.0+ requires compileSdk 37 and 1.20.0+ requires minSdk 24.
    //noinspection GradleDependency
    implementation("androidx.core:core:1.18.0")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.2")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.2")
    implementation("androidx.media3:media3-ui:1.11.2")
    // Transitive dependency of media3; pin a patched version for the Guava
    // CompactHashMap/CompactHashSet deserialization vulnerability.
    implementation("com.google.guava:guava:33.8.0-android")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
}
