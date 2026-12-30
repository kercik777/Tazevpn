plugins {
    id("com.android.library")
    id("kotlin-android")
}

// The key format, signing and verification shared by the app and the KeyGen app.
android {
    namespace = "tkm.vitamin.license"
    compileSdk = 35
    defaultConfig {
        minSdk = 24
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = JavaVersion.VERSION_17.toString()
    }
}
