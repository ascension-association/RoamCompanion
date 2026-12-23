plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "org.ascensionassociation.roamcompanion"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "org.ascensionassociation.roamcompanion"
        // Android 11 is the first version that lets a device owner keep its
        // app from being force-stopped or having its data cleared.
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "0.0.1-trial"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation(libs.junit)
}
