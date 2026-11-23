plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlinx.kover")
}

// Optional local-only inputs. An environment variable wins; otherwise a git-ignored `.env` at the
// repository root supplies the same names for local signing and MFi identity builds. CI has neither,
// so ordinary source builds still contain no keys and no accessory identity.
val dotEnv: Map<String, String> = rootProject.file(".env").takeIf { it.isFile }?.let { env ->
    env.readLines().mapNotNull { raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return@mapNotNull null
        val split = line.indexOf('=')
        if (split <= 0) return@mapNotNull null
        val value = line.substring(split + 1).trim()
            .removeSurrounding("\"").removeSurrounding("'")
            .replace("\${HOME}", System.getProperty("user.home"))
        line.substring(0, split).trim() to value
    }.toMap()
} ?: emptyMap()

fun localInput(name: String): String? =
    providers.environmentVariable(name).orNull ?: dotEnv[name]?.takeIf { it.isNotEmpty() }

val localAuthenticationAssets = localInput("COPLAY_AUTH_ASSETS_DIR")
    ?.let { file(it.replaceFirst("~", System.getProperty("user.home"))).canonicalFile }

// Default ships ARM64 only; request others with -PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64.
val coplayAbis: List<String> = (providers.gradleProperty("coplayAbis").orNull ?: "arm64-v8a")
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }

val mockitoAgent by configurations.creating {
    isTransitive = false
}

android {
    namespace = "run.jianyun.coplay"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "run.jianyun.coplay"
        minSdk = 28
        targetSdk = 37
        // CoPlay has its own release sequence.
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "run.jianyun.coplay.BluetoothMediaProbeInstrumentation"
    }

    localAuthenticationAssets?.let { sourceSets.getByName("main").assets.srcDir(it) }

    // Default ships a single ARM64 APK. ARMv7 (fallback) and x86_64 (emulator) are opt-in via
    // -PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64; each split APK carries exactly one native
    // ABI, so the in-app updater selects the package that matches the device's own ABI.
    splits {
        abi {
            isEnable = true
            reset()
            include(*coplayAbis.toTypedArray())
            isUniversalApk = false
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file(
                localInput("ANDROID_KEYSTORE_PATH")
                    .orEmpty().ifEmpty { "missing-release-keystore.jks" },
            )
            storePassword = localInput("ANDROID_KEYSTORE_PASSWORD").orEmpty()
            keyAlias = localInput("ANDROID_KEY_ALIAS").orEmpty()
            keyPassword = localInput("ANDROID_KEY_PASSWORD").orEmpty()
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = providers.gradleProperty("carTestLabel")
                .map { "-dev-$it" }.getOrElse("-dev")
        }
        release {
            if (providers.gradleProperty("carTestLabel").isPresent) {
                versionNameSuffix = "-car-test-${providers.gradleProperty("carTestLabel").get()}"
            }
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures {
        viewBinding = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // The UI suite covers several SDKs and locale-specific resource sandboxes. With Material 3
        // resources loaded across multiple Robolectric SDK sandboxes, 4g gives a single warm test
        // JVM ample headroom without paying repeated Robolectric sandbox startup penalties.
        unitTests.all {
            it.maxHeapSize = "4g"
        }
    }
    // Baseline existing lint findings (vendor/RestrictedApi/UseKtx/SetTextI18n legacy) so CI
    // gates only NEW regressions. Regenerate with `./gradlew :mobile:updateLintBaseline`.
    lint {
        baseline = file("lint-baseline.xml")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// APKs are named CoPlay-v<versionCode>-<buildType>.apk, the name the GitHub Release carries.
base.archivesName = "CoPlay-v${android.defaultConfig.versionCode}"

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.palette.ktx)
    implementation(libs.google.material)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.17")
    val mockito = "org.mockito:mockito-core:5.20.0"
    testImplementation(mockito)
    mockitoAgent(mockito)
    testImplementation(libs.jmdns)
}

abstract class MockitoAgentProvider : CommandLineArgumentProvider {
    @get:Classpath
    abstract val agentJar: ConfigurableFileCollection

    override fun asArguments(): Iterable<String> = listOf("-javaagent:${agentJar.singleFile.absolutePath}")
}

tasks.withType<Test>().configureEach {
    // Load instrumentation at startup; inline mocks must not rely on dynamic JVM attachment.
    jvmArgumentProviders.add(objects.newInstance<MockitoAgentProvider>().apply {
        agentJar.from(mockitoAgent)
    })
}

// No implicit import. Only the two explicitly selected local runtime assets are allowed.
val credentialAssets = files(android.sourceSets.flatMap { source ->
    source.assets.directories.map { directory ->
        fileTree(directory) {
            include("**/offline-mfi/**", "**/*.pk8", "**/*.p7b", "**/*.key",
                "**/*.pem", "**/*.p12", "**/*.pfx", "**/*.jks", "**/*.keystore")
        }
    }
})
val rejectBundledCredentials by tasks.registering {
    group = "verification"
    description = "Reject unexpected credential files in APK assets."
    val filesToCheck = credentialAssets
    val allowed = localAuthenticationAssets?.let { dir ->
        listOf("identity.pk8", "certificate.p7b").map { dir.resolve("offline-mfi/$it").canonicalFile }.toSet()
    } ?: emptySet()
    inputs.files(filesToCheck)
    doLast {
        check(allowed.all { it.isFile }) { "Explicit local authentication assets are incomplete" }
        val unexpected = filesToCheck.files.filter { it.canonicalFile !in allowed }
        check(unexpected.isEmpty()) { "Unexpected credential files in APK assets" }
    }
}
tasks.named("preBuild") { dependsOn(rejectBundledCredentials) }

// Car-test packages must be standalone. Keep ordinary source/CI builds identity-free.
val verifyStandaloneAuthentication by tasks.registering {
    group = "verification"
    description = "Require the explicit runtime authentication input for a standalone car-test APK."
    val directory = localAuthenticationAssets
    doLast {
        check(directory != null) {
            "Standalone car builds require COPLAY_AUTH_ASSETS_DIR; assembleDebug alone is source-only."
        }
        check(listOf("identity.pk8", "certificate.p7b").all {
            directory.resolve("offline-mfi/$it").let { file -> file.isFile && file.length() > 0 }
        }) { "Standalone CarPlay authentication files are missing or empty" }
    }
}
tasks.named("preBuild") { mustRunAfter(verifyStandaloneAuthentication) }
tasks.register("assembleStandaloneDebug") {
    group = "build"
    description = "Build a standalone car-test APK with explicitly provisioned authentication."
    dependsOn(verifyStandaloneAuthentication, "assembleDebug")
}
tasks.register("assembleStandaloneRelease") {
    group = "build"
    description = "Build a release-package APK with explicitly provisioned authentication, for a first install " +
        "that public GitHub releases then upgrade."
    dependsOn(verifyStandaloneAuthentication, "assembleRelease")
}
