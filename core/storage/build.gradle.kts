plugins {
    id("kuthuri.multiplatform")
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.domain)
            api(libs.okio)
            implementation(libs.serialization.json)
            implementation(libs.serialization.json.okio)
        }
        commonTest.dependencies { implementation(libs.kotlin.test) }
    }
}
