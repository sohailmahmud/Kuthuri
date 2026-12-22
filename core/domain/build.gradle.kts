plugins { id("kuthuri.multiplatform") }

kotlin {
    sourceSets {
        commonMain.dependencies { api(libs.coroutines.core) }
    }
}
