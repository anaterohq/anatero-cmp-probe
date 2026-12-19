// What the app side and the CLI share: the tools, the UI tree, targets, the navigation map, and JSON.
// Plain Kotlin, no Compose, so the CLI can use it on the JVM.
plugins {
    id("com.anatero.library")
    id("com.anatero.library-publish")
}

kotlin {
    sourceSets {
        commonTest.dependencies { implementation(kotlin("test")) }
        jvmTest.dependencies { implementation(kotlin("test-junit")) }
    }
}
