import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.konan.target.Family

plugins { id("kuthuri.multiplatform") }

// What both apps' screens show and do, and everything else the iOS app needs that is not its screens.
kotlin {
    targets.withType<KotlinNativeTarget>().matching { it.konanTarget.family == Family.IOS }.configureEach {
        binaries.framework {
            baseName = "Shared"
            isStatic = true
            // What the app itself uses by name.
            for (module in listOf(
                projects.core.domain, projects.core.security, projects.features.transfers, projects.features.vault,
                projects.integrations.telegram.ios,
            )) export(module)
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.features.imports)
            api(projects.features.vault)
            api(libs.lifecycle.viewmodel.core)
        }
        commonTest {
            kotlin.srcDir("../features/transfers/src/testFixtures")
            dependencies {
                implementation(projects.core.database)
                implementation(projects.core.testing)
                implementation(libs.kotlin.test)
                implementation(libs.coroutines.test)
            }
        }
        matching { it.name == "iosMain" }.configureEach {
            dependencies {
                implementation(projects.core.database)
                api(projects.integrations.telegram.ios)
            }
        }
    }
}
