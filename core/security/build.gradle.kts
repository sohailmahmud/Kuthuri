plugins {
    id("kuthuri.multiplatform")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.okio)
            implementation(libs.serialization.json)
        }
        // Android and the desktop JVM share one implementation.
        for (target in listOf(jvmMain, androidMain)) {
            target.configure { kotlin.srcDir("src/jvmShared/kotlin") }
            target.dependencies { implementation(libs.bouncycastle) }
        }
        jvmTest.dependencies { implementation(libs.kotlin.test) }
    }
}
