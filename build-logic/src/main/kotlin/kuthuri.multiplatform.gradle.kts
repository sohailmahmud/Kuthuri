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
    }

    compilerOptions { allWarningsAsErrors = true }
}
