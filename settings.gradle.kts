pluginManagement {
    includeBuild("build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
        // TDLib built from Telegram's source, by tools/tdlib/build.sh.
        exclusiveContent {
            forRepository { maven(rootDir.resolve("tools/tdlib/repository")) }
            filter { includeGroup("app.kuthuri") }
        }
        // JitPack serves only the prebuilt TDLib; nothing else may resolve from it.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.tdlibx") }
        }
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "kuthuri"

include(
    ":androidApp",
    ":core:domain",
    ":core:security",
    ":core:storage",
    ":core:testing",
    ":core:database",
    ":features:imports",
    ":features:transfers",
    ":features:vault",
    ":integrations:telegram:android",
    ":integrations:telegram:ios",
    ":shared",
)
