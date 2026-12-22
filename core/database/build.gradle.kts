plugins {
    id("kuthuri.multiplatform")
    alias(libs.plugins.sqldelight)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.core.domain)
            api(libs.sqldelight.runtime)
            implementation(libs.sqldelight.coroutines)
        }
        androidMain.dependencies { implementation(libs.sqldelight.android) }
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.coroutines.test)
            implementation(libs.sqldelight.jvm)
        }
    }
}

sqldelight {
    databases {
        create("KuthuriDatabase") {
            packageName = "app.kuthuri.database"
            // One .db file per released schema version; verifySqlDelightMigration upgrades each and compares.
            schemaOutputDirectory = file("src/commonMain/sqldelight/databases")
            verifyMigrations = true
        }
    }
}
