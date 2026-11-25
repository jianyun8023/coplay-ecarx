plugins {
    alias(libs.plugins.android.application) apply false
    id("org.jetbrains.kotlinx.kover") version "0.9.11" apply false
}

apply(from = "gradle/native-core-tests.gradle")
apply(from = "tools/hermes/architecture/production-dependencies.gradle")
subprojects {
    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            buildTypes.named("release") {
                optimization {
                    enable = true
                }
            }
        }
    }
}
