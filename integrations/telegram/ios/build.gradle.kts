import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget

plugins {
    id("kuthuri.multiplatform")
    alias(libs.plugins.kotlin.serialization)
}

// Optional: a directory holding a Linux build of libtdjson.so, which adds RealTdlibTest.
val tdlib = providers.gradleProperty("kuthuri.tdlib.hostLibs").orNull?.takeIf { file("$it/libtdjson.so").exists() }

kotlin {
    if (tdlib != null) {
        targets.withType<KotlinNativeTarget>().matching { it.name == "linuxX64" }.configureEach {
            compilations["test"].cinterops.create("tdjson") { defFile("src/tdlibTest/cinterop/tdjson.def") }
            compilations["test"].defaultSourceSet.kotlin.srcDir("src/tdlibTest/kotlin")
            binaries.all { linkerOpts("-L$tdlib", "-ltdjson", "-rpath", tdlib) }
        }
    }
    sourceSets {
        commonMain {
            // The session and storage provider, which Android runs too.
            kotlin.srcDir("../shared/main")
            dependencies {
                api(projects.core.domain)
                api(projects.core.storage)
                implementation(libs.serialization.json)
            }
        }
        commonTest {
            kotlin.srcDir("../shared/test")
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.coroutines.test)
            }
        }
    }
}
