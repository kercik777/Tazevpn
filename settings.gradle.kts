// Plugin markers are fetched from the same mirrors first: the Gradle Plugin Portal proxies Maven Central, so the
// 429 of a rate-limited runner reaches it just as well (see repositories.gradle.kts).
pluginManagement {
    repositories {
        maven(url = "https://maven.aliyun.com/repository/gradle-plugin")
        gradlePluginPortal()
        google()
        maven(url = "https://maven.aliyun.com/repository/central")
        maven(url = "https://repo.huaweicloud.com/repository/maven/")
        mavenCentral()
    }
}

include(":app")
include(":license-core")
include(":keygen")
rootProject.name = "Vitamin"
