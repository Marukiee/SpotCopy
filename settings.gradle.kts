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
    }
}
rootProject.name = "SpotCopy"
include(":app")
// The updater shared by Mark's apps (a copy of Keeper's android/markupdate; change it there, never here). The card is SpotCopy's own.
include(":markupdate:core")
