plugins { id("kuthuri.multiplatform") }

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.security)
            api(projects.features.transfers)
        }
        jvmTest {
            kotlin.srcDir("../transfers/src/testFixtures")
            dependencies {
                implementation(projects.core.database)
                implementation(projects.core.testing)
                implementation(libs.kotlin.test)
                implementation(libs.coroutines.test)
                implementation(libs.sqldelight.jvm)
            }
        }
    }
}
