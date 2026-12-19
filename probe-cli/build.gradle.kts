plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

// JVM 17, like the libraries, built with whatever JDK runs Gradle.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("com.microsoft.playwright:playwright:1.49.0")
    implementation(project(":probe-model"))
    implementation("org.yaml:snakeyaml:2.3")
    testImplementation(kotlin("test"))
}

application {
    applicationName = "probe"
    mainClass.set("com.anatero.cmp.probe.cli.MainKt")
    // The CLI names an Android app's own port in Host when it calls through adb forward (ProbeClient).
    applicationDefaultJvmArgs = listOf("-Djdk.httpclient.allowRestrictedHeaders=host")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("jdk.httpclient.allowRestrictedHeaders", "host")
}

// The report names the probe that wrote it.
tasks.jar { manifest { attributes("Implementation-Version" to project.version.toString()) } }

// The iOS runner ships with the command: `probe ios` builds it on the Mac it runs on (IosRunner.findRunnerProject).
distributions {
    main {
        contents {
            from(rootProject.file("ios")) {
                into("ios")
                exclude("Samples/**", ".build/**", ".swiftpm/**", "**/xcuserdata/**", "Tests/**")
            }
        }
    }
}
