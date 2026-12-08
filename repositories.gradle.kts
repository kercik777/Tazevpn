// Resolution order, shared by every module and by buildSrc (allprojects + buildSrc both apply this file).
//
// Maven Central answers shared CI runners with HTTP 429 Too Many Requests, and a failed download there fails the
// whole build: the two mirrors of it are asked first, the canonical host stays as the last word for whatever a
// mirror has not caught up with yet. google() leads because the Android artifacts are only there.
repositories {
    google()
    // Maven Central mirrors: the same artifacts, no per-IP rate limit. A mirror that is down or misses an
    // artifact just passes the request on to the next repository.
    maven(url = "https://maven.aliyun.com/repository/central") { name = "MavenCentralAliyun" }
    maven(url = "https://repo.huaweicloud.com/repository/maven/") { name = "MavenCentralHuawei" }
    mavenCentral()
    gradlePluginPortal()
    maven(url = "https://jitpack.io")
}
