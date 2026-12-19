// Lantern's screens, shared by its Android and desktop apps. It compiles against probe's API (probe-noop), and each
// app picks the real one at runtime: probe in debug builds, probe-noop in release.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

kotlin {
    jvmToolchain(17)
    jvm()
    android {
        namespace = "com.anatero.cmp.probe.sample.lantern"
        compileSdk = 37
        minSdk = 28
    }

    sourceSets {
        commonMain.dependencies {
            compileOnly(project(":probe-noop"))
            implementation(anatero.compose.runtime)
            implementation(anatero.compose.foundation)
            implementation(anatero.compose.material3)
            implementation(anatero.compose.ui)
        }
    }
}
