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

rootProject.name = "fit100-companion"

include(":app")
include(":core:model")
include(":core:protocol")
include(":core:export")
include(":core:importer")
include(":core:data")
include(":core:heartrate")
include(":core:meditation")
include(":core:insights")
include(":core:sample")
