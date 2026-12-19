plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Optional: a GEMINI_API_KEY environment variable (e.g. a GitHub secret) becomes the default key.
val bakedKey = (System.getenv("GEMINI_API_KEY") ?: "").filter { it.isLetterOrDigit() || it == '_' || it == '-' }

android {
    namespace = "com.screenai.assistant"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.screenai.assistant"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "2.3"
        buildConfigField("String", "DEFAULT_GEMINI_KEY", "\"$bakedKey\"")
        // Local AI: only 64-bit ARM (every current phone). llama.cpp is compiled from source by CMake, so no model or binary is committed.
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                // Release-grade native code even in debug APKs: unoptimised llama.cpp takes ~20 s to answer
                arguments += listOf("-DANDROID_STL=c++_static", "-DCMAKE_BUILD_TYPE=Release", "-DGGML_OPENMP=OFF")
                cppFlags += listOf("-std=c++17", "-O3", "-DNDEBUG")
                cFlags += listOf("-O3", "-DNDEBUG")
            }
        }
    }

    // A fixed debug key: every build gets the same SHA-1, which Google sign-in needs (see README).
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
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

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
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
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    lint {
        abortOnError = false
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
