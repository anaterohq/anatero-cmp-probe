// The part of probe inside the app, for debug builds only. Release builds take `probe-noop`, the same API doing nothing.
plugins {
    id("com.anatero.compose")
    id("com.anatero.library-publish")
}

kotlin {
    applyDefaultHierarchyTemplate()

    wasmJs { binaries.executable() }

    android {
        // The accessibility service's configuration is an XML resource: it alone can let it read other apps' windows.
        androidResources { enable = true }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":probe-model"))
            implementation("com.anatero.cmp:automation-context:1.0.0")
            implementation(anatero.compose.foundation)
        }
        // Desktop and Android read Compose the same way: its semantics trees, from inside the app.
        val jvmAndAndroidMain by creating { dependsOn(commonMain.get()) }
        jvmMain { dependsOn(jvmAndAndroidMain) }
        androidMain { dependsOn(jvmAndAndroidMain) }
        androidMain.dependencies {
            // Back goes to the window's OnBackPressedDispatcher, as a person's does. Every Compose app has it already.
            implementation("androidx.activity:activity:1.8.2")
        }
        jvmTest.dependencies {
            implementation(kotlin("test-junit"))
        }
    }
}
