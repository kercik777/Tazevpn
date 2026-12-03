plugins {
    id("com.android.application")
    id("kotlin-android")
}

// The developer's tool: generates the key pair and issues activation keys. It is never shipped to users.
setupAppCommon()

android {
    namespace = "tkm.vitamin.keygen"
    defaultConfig {
        applicationId = "tkm.vitamin.keygen"
        versionCode = 1
        versionName = "1.0"
    }
}

dependencies {
    implementation(project(":license-core"))
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    // The private key stays on the device, in EncryptedSharedPreferences.
    implementation("androidx.security:security-crypto:1.1.0")
}
