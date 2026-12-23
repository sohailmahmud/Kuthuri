plugins { id("kuthuri.multiplatform") }

tasks.withType<Test>().configureEach {
    // What many phones allow an app, so that code which holds too much in memory fails here first.
    maxHeapSize = "256m"
    // Optional: moves files of the largest size Telegram takes, which needs about 5 GB of temporary space.
    systemProperty("kuthuri.largeFiles", providers.gradleProperty("kuthuri.largeFiles").getOrElse("false"))
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.domain)
            api(projects.core.storage)
        }
        jvmTest { kotlin.srcDir("src/testFixtures") }
        jvmTest.dependencies {
            implementation(projects.core.database)
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.sqldelight.jvm)
        }
    }
}
