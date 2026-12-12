plugins {
    alias(libs.plugins.android.application)
    id("org.jetbrains.kotlinx.kover")
}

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

val requestedTasks = gradle.startParameter.taskNames.let { args ->
    args.filterIndexed { index, arg -> !arg.startsWith("-") && args.getOrNull(index - 1) != "--tests" }
}
val unitTestsOnly = requestedTasks.isNotEmpty() && requestedTasks.all {
    it.substringAfterLast(':').let { name -> name.startsWith("test") || name.startsWith("kover") }
}

val localAuthenticationAssets = localInput("COPLAY_AUTH_ASSETS_DIR")
    ?.takeIf { it.isNotEmpty() && !unitTestsOnly }
    ?.let { file(it.replaceFirst("~", System.getProperty("user.home"))).canonicalFile }

val coplayAbis: List<String> = (providers.gradleProperty("coplayAbis").orNull ?: "arm64-v8a")
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }

val sourceRevision = if (rootProject.file(".git").exists()) {
    runCatching {
        providers.exec {
            workingDir(rootProject.projectDir)
            commandLine("git", "rev-parse", "--verify", "HEAD")
            isIgnoreExitValue = true
        }.standardOutput.asText.get().trim()
            .takeIf { it.matches(Regex("[0-9a-f]{40}")) }?.take(12)
    }.getOrNull()
} else null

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
        versionCode = 15
        versionName = "1.0.1"
        buildConfigField("String", "SOURCE_REVISION", "\"${sourceRevision ?: "unknown"}\"")
        testInstrumentationRunner = "run.jianyun.coplay.BluetoothMediaProbeInstrumentation"
    }

    localAuthenticationAssets?.let { sourceSets.getByName("main").assets.srcDir(it) }

    androidResources {
        localeFilters.addAll(listOf("en", "zh-rCN", "zh-rTW"))
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf("kotlin/**", "META-INF/*.version")
        }
    }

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
        buildConfig = true
        viewBinding = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "4g"
        }
    }
    lint {
        baseline = file("lint-baseline.xml")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

base.archivesName = "CoPlay-v${android.defaultConfig.versionCode}"

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.18.1")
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
    jvmArgumentProviders.add(objects.newInstance<MockitoAgentProvider>().apply {
        agentJar.from(mockitoAgent)
    })
}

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
