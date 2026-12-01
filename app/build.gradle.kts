plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.oms.browser"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.oms.browser"
        testInstrumentationRunner = "android.test.InstrumentationTestRunner"
        minSdk = 30
        targetSdk = 34
        versionCode = 11
        versionName = "1.0.1"
    }

    // Identical signing resolution to `com.oms.client` (OneMoreStep) so `protectionLevel="signature"`
    // works seamlessly across both APKs on Xiaomi HyperOS!
    signingConfigs {
        create("release") {
            val envStoreFile = System.getenv("OMS_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
            val fallbackDebugStore = file("${System.getProperty("user.home")}/.android/debug.keystore")
            if (envStoreFile != null && file(envStoreFile).exists()) {
                storeFile = file(envStoreFile)
                storePassword = System.getenv("OMS_KEYSTORE_PASSWORD") ?: "android"
                keyAlias = System.getenv("OMS_KEY_ALIAS") ?: "androiddebugkey"
                keyPassword = System.getenv("OMS_KEY_PASSWORD") ?: "android"
            } else if (fallbackDebugStore.exists()) {
                storeFile = fallbackDebugStore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "ENABLE_FAULT_LAB", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Enable Fault Lab on MVP device verification builds as well so P4 walk-throughs work on the shrunk APK!
            buildConfigField("boolean", "ENABLE_FAULT_LAB", "true")
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile?.exists() == true }
                ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.11"
    }

    lint {
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED", "--add-opens=java.base/java.lang=ALL-UNNAMED")
        }
    }
}

dependencies {
    implementation(project(":core:browser-proxy"))
    implementation(project(":core:page-engine"))
    implementation(project(":core:agent-protocol"))
    implementation(project(":core:net-proxy"))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.0")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.compose.runtime:runtime:1.6.7")
    implementation("androidx.compose.foundation:foundation:1.6.7")
    implementation("androidx.compose.animation:animation:1.6.7")
    implementation("androidx.compose.ui:ui:1.6.7")
    implementation("androidx.compose.ui:ui-graphics:1.6.7")
    implementation("androidx.compose.ui:ui-tooling-preview:1.6.7")
    implementation("androidx.compose.material:material-icons-core:1.6.7")
    implementation("androidx.compose.material3:material3:1.2.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    // The platform test runner is available on every supported emulator image.
    val platformOptional = android.sdkDirectory.resolve("platforms/android-${android.compileSdk}/optional")
    androidTestCompileOnly(files(platformOptional.resolve("android.test.base.jar"), platformOptional.resolve("android.test.runner.jar")))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
