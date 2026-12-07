import com.android.build.api.dsl.ApplicationExtension
import com.android.build.gradle.AbstractAppExtension
import com.android.build.gradle.internal.api.BaseVariantOutputImpl
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.plugins.ExtensionAware
import org.gradle.kotlin.dsl.getByName
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmOptions
import java.io.File
import java.util.Base64
import java.util.Properties

private val Project.android get() = extensions.getByName<ApplicationExtension>("android")

/** Read on every call: buildSrc statics live as long as the Gradle daemon, so a cache would keep old versions. */
fun Project.requireMetadata(): Properties = Properties().apply {
    rootProject.file("nb4a.properties").inputStream().use { load(it) }
}

/** A `-P<property>` Gradle property, else the [env] variable (CI), else null. */
private fun Project.buildOption(property: String, env: String): String? =
    (findProperty(property) as String?)?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(env)?.trim()?.takeIf { it.isNotEmpty() }

/** `stable` (default) or `preview`: `-Prawline.channel` / `RAWLINE_CHANNEL`. */
fun Project.buildChannel(): String {
    val channel = buildOption("rawline.channel", "RAWLINE_CHANNEL") ?: "stable"
    if (channel != "stable" && channel != "preview") throw GradleException("rawline.channel must be stable or preview, got $channel")
    return channel
}

/**
 * The last three digits of versionCode: 999 for a stable tag build, the commit count since the last stable tag for a
 * preview, 0 for a local build (`-Prawline.build` / `RAWLINE_BUILD`).
 */
fun Project.buildNumber(): Int {
    val raw = buildOption("rawline.build", "RAWLINE_BUILD") ?: return 0
    return raw.toIntOrNull()?.takeIf { it in 0..999 } ?: throw GradleException("rawline.build must be 0..999, got $raw")
}

fun Project.setupCommon() {
    android.apply {
        buildToolsVersion = "35.0.1"
        compileSdk = 35
        defaultConfig {
            minSdk = 24
            targetSdk = 35
        }
        buildTypes {
            getByName("release") {
                // Release builds are not minified: the core's JNI bindings and the generated JSON models stay as they are.
                isMinifyEnabled = false
            }
        }
        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
        (android as ExtensionAware).extensions.getByName<KotlinJvmOptions>("kotlinOptions").apply {
            jvmTarget = JavaVersion.VERSION_17.toString()
        }
        lint {
            showAll = true
            checkAllWarnings = true
            checkReleaseBuilds = true
            warningsAsErrors = true
            textOutput = project.file("build/lint.txt")
            htmlOutput = project.file("build/lint.html")
        }
        packaging {
            resources.excludes.addAll(
                listOf(
                    "**/*.kotlin_*",
                    "/META-INF/*.version",
                    "/META-INF/native/**",
                    "/META-INF/native-image/**",
                    "/META-INF/INDEX.LIST",
                    // jsch and jspecify (pulled in by security-crypto) both ship this OSGi manifest.
                    "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                    "DebugProbesKt.bin",
                    "com/**",
                    "org/**",
                    "**/*.java",
                    "**/*.proto",
                    "okhttp3/**"
                )
            )
        }
        (this as? AbstractAppExtension)?.apply {
            buildTypes {
                getByName("release") {
                    isShrinkResources = false
                }
                getByName("debug") {
                    applicationIdSuffix = "debug"
                    debuggable(true)
                    jniDebuggable(true)
                }
            }
        }
    }
}

/**
 * Release signing: the environment (CI secrets) first - SIGNING_KEYSTORE_B64 (base64 keystore),
 * SIGNING_STORE_PASSWORD, SIGNING_KEY_ALIAS, SIGNING_KEY_PASSWORD (defaults to the store password) - and otherwise
 * the keys kept in signing/ ([applyRepositorySigning]). So a build from a downloaded copy of this repository is
 * signed exactly like the released APKs and installs over them. Debug builds always use the SDK debug key.
 */
fun Project.setupAppCommon() {
    setupCommon()

    val keystoreB64 = System.getenv("SIGNING_KEYSTORE_B64")?.trim()
    if (keystoreB64.isNullOrEmpty()) {
        applyRepositorySigning()
        return
    }
    fun requireEnv(name: String) = System.getenv(name)?.takeIf { it.isNotEmpty() }
        ?: throw GradleException("SIGNING_KEYSTORE_B64 is set but $name is missing")
    val storePass = requireEnv("SIGNING_STORE_PASSWORD")
    val alias = requireEnv("SIGNING_KEY_ALIAS")
    val keyPass = System.getenv("SIGNING_KEY_PASSWORD")?.takeIf { it.isNotEmpty() } ?: storePass
    val keystore = layout.buildDirectory.file("signing/release.keystore").get().asFile
    keystore.parentFile.mkdirs()
    keystore.writeBytes(Base64.getMimeDecoder().decode(keystoreB64))
    applyReleaseSigning(keystore, storePass, alias, keyPass)
}

/** Signs the release build with [keystore]; the one place the signing config is made. */
private fun Project.applyReleaseSigning(keystore: File, storePass: String, alias: String, keyPass: String) {
    android.apply {
        val release = signingConfigs.create("release").apply {
            storeFile = keystore
            storeType = "PKCS12"
            storePassword = storePass
            keyAlias = alias
            keyPassword = keyPass
            // Every scheme the APK format has, each covering what the older one cannot:
            // v1 - the JAR signature, the only one Android 6 and older read;
            // v2 - the whole-file signature, verified before the app runs;
            // v3 - the same with the key-rotation data and a per-signer proof;
            // v4 - the .idsig next to the APK, which only adb's incremental install uses.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
        buildTypes.getByName("release").signingConfig = release
    }
}

/**
 * The app's own key from signing/ (signing.properties): the app and the keygen each have one, chosen by the module
 * name. Nothing happens when the directory is missing, so a stripped copy still builds (unsigned).
 */
private fun Project.applyRepositorySigning() {
    val propertiesFile = rootProject.file("signing/signing.properties")
    if (!propertiesFile.isFile) return
    val properties = Properties()
    propertiesFile.inputStream().use { properties.load(it) }
    val prefix = if (name == "keygen") "keygen" else "vitamin"
    fun value(key: String) = properties.getProperty("$prefix.$key")?.trim()?.takeIf { it.isNotEmpty() }
    val keystore = rootProject.file("signing/" + (value("storeFile") ?: return))
    if (!keystore.isFile) return
    val storePass = value("storePassword") ?: return
    val alias = value("keyAlias") ?: return
    val keyPass = value("keyPassword") ?: storePass
    applyReleaseSigning(keystore, storePass, alias, keyPass)
}

fun Project.setupApp() {
    val metadata = requireMetadata()
    val pkgName = metadata.getProperty("PACKAGE_NAME")
    val baseVersion = metadata.getProperty("VERSION_NAME")
    val versionIndex = metadata.getProperty("VERSION_CODE").toInt()
    val coreRef = metadata.getProperty("THRONE_AAR_REF") ?: metadata.getProperty("THRONE_CORE_REF")
    val preview = buildChannel() == "preview"
    val build = buildNumber()
    android.apply {
        defaultConfig {
            applicationId = pkgName
            versionCode = versionIndex * 1000 + build
            versionName = if (preview) "$baseVersion-pre.$build" else baseVersion
            buildConfigField("String", "THRONE_CORE_REF", "\"$coreRef\"")
            buildConfigField("boolean", "PREVIEW", preview.toString())
        }
    }
    setupAppCommon()

    // -Pminify=true runs the release build through R8; that is what the "release-r8" build in CI asks for. It stays
    // off otherwise: the passes are kept as the rules in app/proguard-rules.pro describe them, and that file carries
    // -dontobfuscate, so R8 shrinks and optimises here - it renames nothing.
    val minify = providers.gradleProperty("minify").orNull?.trim()?.toBoolean() ?: false

    android.apply {
        this as AbstractAppExtension

        buildTypes {
            getByName("release") {
                isMinifyEnabled = minify
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    file("proguard-rules.pro")
                )
            }
        }

        // RawlineCore is built for android/arm64, android/arm and android/amd64, but the app ships arm64-v8a only.
        // -PrawlineAbis=armeabi-v7a,x86_64 builds other splits as well (several ABIs also add a universal APK).
        val abis = (findProperty("rawlineAbis") as String?)
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf("arm64-v8a")
        splits.abi {
            reset()
            isEnable = true
            isUniversalApk = abis.size > 1
            abis.forEach { include(it) }
        }

        // One variant only: the two the upstream had were built from the same sources and dependencies.
        flavorDimensions += "vendor"
        productFlavors {
            create("oss")
        }

        // VitaminVpn-<versionName>[-<flavor>]-<abi>[-<buildType>][-unsigned].apk; oss release = VitaminVpn-<versionName>-<abi>.apk
        applicationVariants.all {
            val variant = this
            outputs.all {
                this as BaseVariantOutputImpl
                outputFileName = "VitaminVpn-${variant.versionName}" + outputFileName.removePrefix(project.name)
                    .replace("-release", "")
                    .replace("-oss", "")
            }
        }
    }
}
