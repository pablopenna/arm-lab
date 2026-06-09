plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.rockmary.armlab"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.rockmary.armlab"
        minSdk = 24
        // Pinned to 28 on purpose: Android 10+ (API 29+) blocks execve() of binaries
        // in the app's writable storage (W^X / SELinux). Targeting <= 28 keeps the
        // lenient untrusted_app_27 domain that lets us run compiled programs. This is
        // the Termux mechanism and is why ARM Lab is sideload-only. DO NOT bump.
        targetSdk = 28
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            // Only ship/execute on real ARM CPUs. arm32 (armeabi-v7a) is for older
            // 32-bit-capable devices; it will be unavailable on 64-bit-only phones.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        jniLibs {
            // Force extraction of native libs into nativeLibraryDir at install time.
            // The bundled as/ld are shipped as lib*.so and must land on disk with
            // execute permission so we can execve() them.
            useLegacyPackaging = true
        }
    }
    // externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    // ^ enabled once the NDK is installed and cpp sources exist (build step 1+).
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}