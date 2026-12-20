plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.couchbrowser.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.couchbrowser.tv"
        minSdk = 23
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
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

    lint {
        // Project policy: targetSdk 34 intentionally targets Android TV 14 / Google TV 14.
        disable += "OldTargetApi"
    }
}

dependencies {
    // androidx.webkit 1.18.0 requires minSdk 24; the app continues to support minSdk 23.
    //noinspection GradleDependency
    implementation("androidx.webkit:webkit:1.12.1")
}
