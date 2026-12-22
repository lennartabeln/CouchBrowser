plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseVersionName: String? = providers.gradleProperty("versionName").orNull
val releaseVersionCode: Int? = providers.gradleProperty("versionCode").orNull?.toIntOrNull()

android {
    namespace = "de.couchbrowser.tv"
    compileSdk = 35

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

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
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

    lint {
        // Project policy: targetSdk 34 intentionally targets Android TV 14 / Google TV 14.
        disable += "OldTargetApi"
    }
}

dependencies {
    // androidx.webkit 1.18.0 requires minSdk 24; the app continues to support minSdk 23.
    //noinspection GradleDependency
    implementation("androidx.webkit:webkit:1.12.1")
    // FileProvider for handing downloaded update APKs to the package installer.
    //noinspection GradleDependency
    implementation("androidx.core:core:1.7.0")
}
