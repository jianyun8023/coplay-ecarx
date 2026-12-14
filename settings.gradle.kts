pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository {
                ivy {
                    url = uri("https://codeload.github.com/lostromb/concentus")
                    patternLayout { artifact("zip/[revision]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeModule("org.concentus", "concentus") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "coplay"
include(":app")
include(":shared")
