import java.util.Properties

plugins {
    id("com.android.application")
    alias(libs.plugins.kotlin.compose)
}

val localProperties = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

/** From local.properties, or a Gradle property. Never commit these values. */
fun secret(name: String): String =
    localProperties.getProperty(name) ?: providers.gradleProperty(name).orNull ?: ""

val apiId = secret("telegram.apiId").toIntOrNull() ?: 0
val apiHash = secret("telegram.apiHash")
val signingStore = secret("signing.storeFile")

android {
    namespace = "app.kuthuri.android"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "app.kuthuri"
        minSdk = 26
        targetSdk = 37
        // Google Play takes each code once, so it goes up with every upload, also of a test version.
        versionCode = 1
        versionName = "0.9.0"
        buildConfigField("int", "TELEGRAM_API_ID", apiId.toString())
        buildConfigField("String", "TELEGRAM_API_HASH", "\"$apiHash\"")
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    // The privacy policy and licenses, shown in the app.
    sourceSets["main"].assets.srcDir(rootProject.file("docs/legal"))

    if (signingStore.isNotEmpty()) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(signingStore)
            storePassword = secret("signing.storePassword")
            keyAlias = secret("signing.keyAlias")
            keyPassword = secret("signing.keyPassword").ifEmpty { secret("signing.storePassword") }
        }
    }

    buildTypes {
        release {
            // Without a key the result is unsigned and cannot be installed, but still shows whether it builds.
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    testOptions.unitTests.isIncludeAndroidResources = true
    testOptions.unitTests.all {
        // Each class starts several Android versions, and can do so next to the others.
        it.maxParallelForks = 3
        it.maxHeapSize = "1g"
    }

    splits.abi {
        // TDLib is about 20 MB per architecture. In a bundle, Google Play does the splitting.
        isEnable = gradle.startParameter.taskNames.none { "bundle" in it.lowercase() }
        reset()
        include("arm64-v8a", "armeabi-v7a", "x86_64")
        isUniversalApk = false
    }
}

// The third-party TDLib package also has a build for old PCs, which nothing here is made for.
androidComponents.onVariants { it.packaging.jniLibs.excludes.add("lib/x86/**") }

/** Stops a release that would build but must not reach anyone. */
val checkRelease by tasks.registering {
    val problems = buildList {
        if (apiId == 0 || apiHash.isEmpty()) add("telegram.apiId and telegram.apiHash are not set, so the app could not connect.")
        if (signingStore.isEmpty()) add("signing.storeFile is not set, so Google Play would refuse it.")
        if (!providers.gradleProperty("kuthuri.tdlib.source").map(String::toBoolean).getOrElse(false)) {
            add("TDLib is the third-party package. Run tools/tdlib/build.sh and pass -Pkuthuri.tdlib.source=true.")
        }
    }
    val packages = configurations.named("releaseRuntimeClasspath").map { classpath ->
        classpath.incoming.resolutionResult.allComponents.map { it.id }.filterIsInstance<ModuleComponentIdentifier>()
            .map { "${it.group}:${it.module}" }
    }
    val licenses = rootProject.file("docs/legal/licenses.md")
    inputs.file(licenses)
    doLast {
        val named = Regex("[a-z][\\w-]*(\\.[\\w-]+)+(:[\\w-]+)?|androidx").findAll(licenses.readText().substringBefore("## Boost")).map { it.value }.toSet()
        val unnamed = packages.get().filter { name -> named.none { name == it || name.startsWith("$it.") || name.startsWith("$it:") } }
        val all = problems + unnamed.map { "$it is not in docs/legal/licenses.md." }
        if (all.isNotEmpty()) throw GradleException("Not ready for release:\n" + all.joinToString("\n") { "- $it" })
    }
}
// What is uploaded to Google Play. APKs can be built without all this, to try things out.
tasks.matching { it.name == "bundleRelease" || it.name == "preReleaseBuild" && gradle.startParameter.taskNames.any { asked -> asked.endsWith("bundleRelease") } }
    .configureEach { dependsOn(checkRelease) }

kotlin {
    jvmToolchain(21)
    compilerOptions { allWarningsAsErrors = true }
}

dependencies {
    implementation(projects.core.database)
    implementation(projects.features.imports)
    implementation(projects.features.transfers)
    implementation(projects.features.vault)
    implementation(projects.integrations.telegram.android)
    implementation(projects.shared)
    implementation(libs.coroutines.android)
    implementation(libs.koin.android)
    implementation(libs.koin.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.lifecycle.runtime)
    implementation(libs.core.ktx)
    implementation(libs.work.runtime)
    implementation(libs.exifinterface)
    implementation(libs.zxing)
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.work.testing)
    testImplementation(libs.sqldelight.android)
}
