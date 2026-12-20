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
        // Projektvorgabe: targetSdk 34 ist bewusst auf Android TV 14 / Google TV 14 ausgerichtet.
        disable += "OldTargetApi"
    }
}

dependencies {
    // androidx.webkit 1.18.0 setzt minSdk 24 voraus; die App unterstuetzt weiterhin minSdk 23.
    //noinspection GradleDependency
    implementation("androidx.webkit:webkit:1.12.1")
}
