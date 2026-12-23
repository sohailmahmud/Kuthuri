plugins { id("org.jetbrains.kotlin.multiplatform") }

// What tests of the shared modules need from the machine they run on. Not part of any app.
kotlin {
    jvmToolchain(21)
    jvm()
    if (providers.gradleProperty("kuthuri.ios").orNull.toBoolean()) {
        iosSimulatorArm64()
        iosArm64()
        linuxX64()
    }
    sourceSets {
        commonMain.dependencies {
            api(libs.sqldelight.runtime)
            api(libs.okio)
        }
        jvmMain.dependencies { implementation(libs.sqldelight.jvm) }
        nativeMain.dependencies { implementation(libs.sqldelight.native) }
    }
    compilerOptions {
        allWarningsAsErrors = true
    }
}
