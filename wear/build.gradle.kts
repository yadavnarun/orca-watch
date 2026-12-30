plugins {
    id("com.android.application")
}

android {
    namespace = "dev.orcawatch"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.orcawatch"
        minSdk = 33 // Wear OS 4: the first with the platform X25519 keys Orca's encryption needs
        targetSdk = 36
        versionCode = 100
        versionName = "1.0.0"
    }

    // Debuggable apps run many times slower on the watch, which shows when Orca sends long lists.
    // Same signature as debug, so either installs over the other; pairing needs the debug one (run-as).
    buildTypes {
        // -Pfast: debug-only screens at release speed.
        debug { isDebuggable = !project.hasProperty("fast") }
        release {
            signingConfig = signingConfigs.getByName("debug")
            // Leaves out unused library code, most of it; the watch then installs and starts it faster.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // OkHttp calls a few Android methods that are only stubs in local unit tests.
    testOptions.unitTests.isReturnDefaultValues = true
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("androidx.wear:wear-ongoing:1.1.0") // shows on the watch face that a bot is still working
    implementation("androidx.wear.tiles:tiles:1.6.2")
    implementation("androidx.wear.protolayout:protolayout:1.4.2")
    implementation("androidx.wear.watchface:watchface-complications-data-source:1.3.0")
    implementation("androidx.concurrent:concurrent-futures:1.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213") // Android's own copy is a stub in unit tests
}
