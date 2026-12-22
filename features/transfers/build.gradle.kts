plugins { id("kuthuri.multiplatform") }

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.domain)
            api(projects.core.storage)
        }
        jvmTest.dependencies {
            implementation(projects.core.database)
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.sqldelight.jvm)
        }
    }
}
