pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
        exclusiveContent {
            forRepository {
                ivy("https://api.nuget.org/v3-flatcontainer/") {
                    name = "WindowsNativeCodecs"
                    patternLayout { artifact("[module]/[revision]/[module].[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter {
                includeModule("nuget", "libheif.native.runtime")
                includeModule("nuget", "microsoft.web.webview2")
            }
        }
    }
}

rootProject.name = "YummyDroid"
include(":client-data", ":client-core", ":client-player")
project(":client-player").projectDir = file("shared/player")
project(":client-core").projectDir = file("shared/core")
project(":client-data").projectDir = file("shared/data")
if (!providers.gradleProperty("desktopOnly").isPresent) {
    include(":app", ":data", ":client-check")
    project(":client-check").projectDir = file("tools/client-check")
    project(":app").projectDir = file("platforms/android/app")
    project(":data").projectDir = file("platforms/android/data")
}
include(":desktop")
project(":desktop").projectDir = file("platforms/windows")
