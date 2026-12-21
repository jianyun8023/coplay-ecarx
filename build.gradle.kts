plugins {
    alias(libs.plugins.android.application) apply false
    id("org.jetbrains.kotlinx.kover") version "0.9.11" apply false
}

apply(from = "gradle/native-core-tests.gradle")
apply(from = "gradle/test-sharding.gradle")
apply(from = "tools/hermes/architecture/production-dependencies.gradle")

val productionLint: com.android.build.api.dsl.Lint.() -> Unit = {
    error += setOf(
        "StringFormatInvalid",
        "StringFormatMatches",
        "StringFormatCount",
        "MissingTranslation",
        "ExtraTranslation",
        "VectorRaster",
        "UnspecifiedRegisterReceiverFlag",
        "UnusedResources",
    )
    disable += setOf("UseKtx", "ChromeOsAbiSupport")
}

subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            lint(productionLint)
            buildTypes.named("release") {
                optimization {
                    enable = true
                }
            }
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            lint(productionLint)
        }
    }
}
