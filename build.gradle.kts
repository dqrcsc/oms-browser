plugins {
    id("com.android.application") version "8.4.1" apply false
    id("com.android.library") version "8.4.1" apply false
    id("org.jetbrains.kotlin.android") version "1.9.23" apply false
    id("org.jetbrains.kotlin.jvm") version "1.9.23" apply false
}

// Keep external shared `:core:net-proxy` build outputs inside OmsBrowser's own build directory
// so `../one_more_step` working tree remains untouched.
project(":core:net-proxy") {
    layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("ext-net-proxy"))
}
