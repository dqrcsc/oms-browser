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
        versionCode = 13
        versionName = "1.1.0"
    }

    // Identical signing resolution to `com.oms.client` (OneMoreStep) so `protectionLevel="signature"`
    // works seamlessly across both APKs on Xiaomi HyperOS!
    signingConfigs {
        create("release") {
            val envStoreFile = System.getenv("OMS_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
            val fallbackDebugStore = file("${System.getProperty("user.home")}/.android/debug.keystore")
            if (envStoreFile != null) {
                // A dedicated keystore must come with its own credentials; never guess "android".
                require(file(envStoreFile).exists()) { "OMS_KEYSTORE_FILE does not exist: $envStoreFile" }
                fun requiredEnv(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
                    ?: throw GradleException("$name must be set when OMS_KEYSTORE_FILE is used")
                storeFile = file(envStoreFile)
                storePassword = requiredEnv("OMS_KEYSTORE_PASSWORD")
                keyAlias = requiredEnv("OMS_KEY_ALIAS")
                keyPassword = requiredEnv("OMS_KEY_PASSWORD")
            } else if (fallbackDebugStore.exists()) {
                // Current OTA installs and the QingJian host are signed with this key, so it remains
                // the default; the warning keeps the choice visible on every release build.
                logger.warn(
                    "OmsBrowser: release is signed with ~/.android/debug.keystore. OTA and the " +
                        "same-signature IPC permission trust this certificate. Set OMS_KEYSTORE_FILE to use a release key."
                )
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
            // Fault Lab toggles (withhold receipts, simulate IPC offline) must not reach daily users.
            // Verification walk-throughs on the shrunk APK opt in with -Poms.faultLab=true.
            val faultLab = (project.findProperty("oms.faultLab") as String?)?.toBoolean() == true
            buildConfigField("boolean", "ENABLE_FAULT_LAB", faultLab.toString())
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
