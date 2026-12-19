// Lantern on Android. Debug builds take probe, release builds probe-noop: no server, no accessibility service and
// no INTERNET permission reach a release APK.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.anatero.cmp.probe.sample.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.anatero.cmp.probe.sample"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":sample:lantern"))
    implementation("androidx.activity:activity-compose:1.12.1")
    debugImplementation(project(":probe"))
    releaseImplementation(project(":probe-noop"))
}
