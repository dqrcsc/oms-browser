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

rootProject.name = "OmsBrowser"

include(":app")
include(":core:browser-proxy")
include(":core:page-engine")
include(":core:agent-protocol")

// Reuse QingJian (OneMoreStep) pure-Kotlin non-VPN proxy stack without duplicating protocol code.
include(":core:net-proxy")
project(":core:net-proxy").projectDir = file("../one_more_step/android-app/core/net-proxy")
