plugins { id("com.android.library") }

android {
    namespace = "app.kuthuri.telegram"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    // The session and storage provider, which iOS runs too.
    sourceSets["main"].kotlin.srcDir("../shared/main")
    sourceSets["test"].kotlin.srcDirs("../shared/test", "../shared/fake")
    testOptions.unitTests.all { test ->
        // Optional: a directory holding a desktop build of libtdjni.so, which enables NativeTdlibTest.
        providers.gradleProperty("kuthuri.tdlib.hostLibs").orNull?.let {
            test.jvmArgs("-Djava.library.path=$it", "-Dkuthuri.tdlib.host=true")
        }
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions { allWarningsAsErrors = true }
}

dependencies {
    api(projects.core.domain)
    api(projects.core.storage)
    // Releases use what tools/tdlib/build.sh makes from the same source. It takes too long for everyday work.
    val fromSource = providers.gradleProperty("kuthuri.tdlib.source").map(String::toBoolean).getOrElse(false)
    implementation(if (fromSource) libs.tdlib.source else libs.tdlib)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}
