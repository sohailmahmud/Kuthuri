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
        iosArm64()
        iosSimulatorArm64()
        // Not shipped. Runs the shared tests as native code, the way iOS does, on machines other than a Mac.
        linuxX64 {
            // SQLite is part of iOS. Linux needs libsqlite3-dev, made for a newer C library than Kotlin's.
            binaries.all { linkerOpts("-L/usr/lib/x86_64-linux-gnu", "-lsqlite3", "--allow-shlib-undefined") }
        }
    }

    compilerOptions { allWarningsAsErrors = true }
}
