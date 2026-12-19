// What release builds take instead of `probe`: the same API, doing nothing.
plugins {
    id("com.anatero.compose")
    id("com.anatero.library-publish")
}

kotlin {
    // Compose 1.13 checks that a wasmJs target's browser tests are bundled with Skiko, which needs an executable.
    wasmJs { binaries.executable() }
}
