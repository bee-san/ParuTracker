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

rootProject.name = "ParuTracker"

include(":app")
include(":core:model")
include(":core:designsystem")
include(":core:map")
include(":core:database")
include(":core:network")
include(":data:auth")
include(":data:tracking")
include(":data:circles")
include(":data:timeline")
include(":data:places")
include(":data:control")
include(":sync")
include(":location-api")
include(":location-gms")
include(":location-platform")
