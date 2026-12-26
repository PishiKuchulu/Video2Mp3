plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release signing is env-driven (CI secrets): it activates ONLY when
// V2M_KEYSTORE_FILE points at a keystore. Without it the release build
// stays unsigned, exactly as before. Secrets never live in the repo.
val v2mKeystoreFile: String? =
    System.getenv("V2M_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }

android {
    namespace = "com.v2m.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.v2m.app"
        minSdk = 26
        targetSdk = 35
        // The signed-release workflow injects the tag's version so the
        // installed versionName always matches its release tag (the
        // in-app updater compares the two). Local builds keep 1.0.0/1.
        versionCode = System.getenv("V2M_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = System.getenv("V2M_VERSION_NAME")?.takeIf { it.isNotBlank() } ?: "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resourceConfigurations += listOf("en", "fa")

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    signingConfigs {
        if (v2mKeystoreFile != null) {
            create("release") {
                storeFile = file(v2mKeystoreFile)
                storePassword = System.getenv("V2M_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("V2M_KEY_ALIAS")
                keyPassword = System.getenv("V2M_KEY_PASSWORD")
                System.getenv("V2M_KEYSTORE_TYPE")?.takeIf { it.isNotBlank() }
                    ?.let { storeType = it }
            }
        }
    }

    buildTypes {
        release {
            if (v2mKeystoreFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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

    packaging {
        jniLibs {
            // Required for uncompressed, page-aligned native libraries (16 KB page size ready)
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.kotlinx.coroutines.android)

    // Lightweight 16 KB page-size aligned LAME MP3 encoder (LGPL)
    implementation(libs.tandroid.lame)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}
