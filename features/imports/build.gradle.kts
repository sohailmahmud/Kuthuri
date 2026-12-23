plugins {
    id("kuthuri.multiplatform")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.features.transfers)
            implementation(libs.serialization.json)
            implementation(libs.serialization.json.okio)
        }
        // Android and the desktop JVM share one implementation.
        for (target in listOf(jvmMain, androidMain)) target.configure { kotlin.srcDir("src/jvmShared/kotlin") }
        commonTest.dependencies {
            implementation(projects.core.testing)
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
        }
    }
}
