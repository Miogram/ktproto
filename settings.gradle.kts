pluginManagement {
    includeBuild("build-logic")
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

rootProject.name = "ktproto"

include(":ktproto-core")
include(":ktproto-mtproto")
include(":ktproto-api")
include(":ktproto-secret")
include(":ktproto-crypto")
include(":ktproto-transport")
include(":ktproto-session")
include(":ktproto-testing")
include(":ktproto-client")
include(":integration-tests")
include(":ktproto-android")
include(":ktproto-bom")
include(":samples:r8-probe")
include(":docs-samples")
