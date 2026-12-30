// Resolution order, shared by every module and by buildSrc (allprojects + buildSrc both apply this file).
//
// Maven Central answers shared CI runners with HTTP 429 Too Many Requests, and a failed download there fails the
// whole build: its mirror is asked first, the canonical host follows as the authoritative fallback. One mirror,
// not several — every extra repository is another index that can answer wrongly. Plugins are resolved separately,
// from the authoritative repositories only (settings.gradle.kts).
repositories {
    // The Android artifacts are only here, and Google's host is not rate limited.
    google()
    // A full copy of Maven Central, without the per-IP limit of repo1.
    maven(url = "https://maven.aliyun.com/repository/central") { name = "MavenCentralMirror" }
    mavenCentral()
    gradlePluginPortal()
    maven(url = "https://jitpack.io")
}
