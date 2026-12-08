// Plugin markers come from the authoritative repositories only. A mirror of Maven Central is right for the
// dependencies themselves (repositories.gradle.kts), but a plugin that a mirror serves differently — or with an
// index of its own that lags — fails the whole configuration, and the plugin portal is not rate-limited the way
// the shared runner addresses of Maven Central are.
pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

include(":app")
include(":license-core")
include(":keygen")
rootProject.name = "Vitamin"
