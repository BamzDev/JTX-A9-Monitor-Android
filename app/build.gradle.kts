plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "id.bench.jtxa9"
    compileSdk = 35
    defaultConfig {
        applicationId = "id.bench.jtxa9"
        minSdk = 23
        targetSdk = 28
        versionCode = 1
        versionName = "0.1-prototype"
    }
}

dependencies {
    implementation("com.github.mik3y:usb-serial-for-android:3.8.1")
}
