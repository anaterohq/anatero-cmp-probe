// Lantern on desktop, with probe on 127.0.0.1:4251: `./gradlew :sample:desktop:run`.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    application
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":sample:lantern"))
    implementation(project(":probe"))
    implementation(compose.desktop.currentOs)
}

application { mainClass.set("com.anatero.cmp.probe.sample.desktop.MainKt") }
