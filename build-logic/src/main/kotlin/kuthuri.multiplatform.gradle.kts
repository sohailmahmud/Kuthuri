import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    jvmToolchain(21)

    // The JVM target exists so shared logic is testable without a device.
    jvm()

    android {
        namespace = "app.kuthuri" + project.path.replace(':', '.')
        compileSdk = 37
        minSdk = 26
    }

    if (providers.gradleProperty("kuthuri.ios").orNull.toBoolean()) {
        // SQLite is part of iOS.
        for (target in listOf(iosArm64(), iosSimulatorArm64())) target.binaries.all { linkerOpts("-lsqlite3") }
        // Not shipped. Runs the shared tests as native code, the way iOS does, on machines other than a Mac.
        linuxX64 {
            // Linux needs libsqlite3-dev, made for a newer C library than Kotlin's.
            binaries.all { linkerOpts("-L/usr/lib/x86_64-linux-gnu", "-lsqlite3", "--allow-shlib-undefined") }
        }
    }

    compilerOptions { allWarningsAsErrors = true }
}

// A test on a machine elsewhere leaves nothing but its log.
tasks.withType<AbstractTestTask>().configureEach {
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// By default the tests run without the simulator being started, and so without services of iOS such as the one that knows file types.
providers.gradleProperty("kuthuri.simulator").orNull?.let { booted ->
    tasks.withType<KotlinNativeSimulatorTest>().configureEach {
        standalone = false
        device = booted
    }
}
