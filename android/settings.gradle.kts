pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com[.]android.*")
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com[.]google[.]android.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com[.]android.*")
                includeGroupByRegex("com[.]google[.](android|mlkit|firebase).*")
            }
        }
        mavenCentral()
    }
}
rootProject.name = "Cubby"
include(":app-student", ":app-kiosk", ":core-network", ":core-ui", ":core-scan")
