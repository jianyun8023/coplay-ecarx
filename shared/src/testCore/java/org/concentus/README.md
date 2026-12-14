# Concentus test dependency

CoPlay uses the Java port of the Opus reference library from [lostromb/concentus](https://github.com/lostromb/concentus) to check the Rust Opus codec in JVM and device tests.

On the first test build, Gradle downloads the source ZIP at commit `3885c4e46513ef0fc81fca100189e54f1714c6ca` and verifies its SHA-256 in [native-core-tests.gradle](../../../../../../gradle/native-core-tests.gradle). It compiles the unmodified files under `Java/Concentus/src/main/java/org/concentus` into a test-only JAR and caches the archive for offline reuse.

The [BSD-style license](LICENSE) retains the Opus copyright notices.
