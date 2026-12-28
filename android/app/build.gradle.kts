plugins {
    alias(libs.plugins.android.application)
}

val fltrMobileAar = layout.buildDirectory.file("generated/fltrMobile/fltrmobile.aar")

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
        versionCode = 10
        versionName = "0.0.10-trial"
        ndk.abiFilters += "arm64-v8a" // all the filter is built for
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The phone's filter: FLTR-appliance's mobile/ package at the commit in
// tools/appliance.version, bound by gomobile. It needs Go, and the NDK in the
// Android SDK.
val buildFltrMobile by tasks.registering(Exec::class) {
    val script = rootProject.file("tools/build-fltr-mobile.sh")
    inputs.file(script)
    inputs.file(rootProject.file("tools/appliance.version"))
    inputs.property("localAppliance", providers.environmentVariable("FLTR_APPLIANCE_DIR").orElse(""))
    outputs.file(fltrMobileAar)
    val sdk = androidComponents.sdkComponents.sdkDirectory
    doFirst { environment("ANDROID_HOME", sdk.get().asFile.path) }
    commandLine("sh", script.path, fltrMobileAar.get().asFile.path)
}

dependencies {
    implementation(files(fltrMobileAar).builtBy(buildFltrMobile))
    implementation(libs.zxing.android.embedded)
    implementation(libs.androidx.core) // the scanner needs it, but doesn't say so
    testImplementation(libs.junit)
    testImplementation(libs.json) // Android has it, but the unit tests' Android is empty
}
