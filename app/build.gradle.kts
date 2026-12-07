plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.caving.app"
    // 37.1: Compose 1.13 (BOM 2026.12) needs Android API 37.1 to compile against.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.caving.app"
        minSdk = 27
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // Instrumented tests (src/androidTest), run on an emulator: see docs/building-and-testing.md.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The shared debug key signs builds on every machine alike, so an APK built on Linux installs
    // over one built on Windows: debug.keystore in the project folder (gitignored), else the file
    // named by `caving.debugKeystore` in ~/.gradle/gradle.properties. Otherwise ~/.android's is used.
    signingConfigs {
        getByName("debug") {
            val shared = listOfNotNull(
                rootProject.file("debug.keystore"),
                providers.gradleProperty("caving.debugKeystore").orNull?.let { file(it) },
            ).firstOrNull { it.exists() }
            if (shared != null) storeFile = shared
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Personal sideloaded build: sign with the debug key unless you configure your own.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    // android.util.Log etc. do nothing in JVM unit tests instead of throwing.
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.exifinterface)
    implementation(libs.markdown.renderer.m3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    // org.xmlpull for unit tests (Android has its own KXml at runtime; android.jar only has stubs).
    testImplementation(libs.kxml2)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
