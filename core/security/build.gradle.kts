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
        nativeMain.dependencies { implementation(libs.cryptography.core) }
        matching { it.name == "iosMain" }.configureEach { dependencies { implementation(libs.cryptography.cryptokit) } }
        commonTest.dependencies { implementation(libs.kotlin.test) }
        // CryptoKit only exists on Apple's systems. Elsewhere the same code is tested with OpenSSL.
        matching { it.name == "linuxX64Test" }.configureEach { dependencies { implementation(libs.cryptography.openssl) } }
        jvmTest.dependencies { implementation(libs.kotlin.test) }
    }
}
