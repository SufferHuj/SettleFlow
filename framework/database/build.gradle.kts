plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
    alias(libs.plugins.jooq.codegen)
}

dependencies {
    api(projects.framework.core)
    api(libs.bundles.database.ro)
    jooqCodegen(libs.jooq.meta.extensions)
}

val ddlMigrationsDir = layout.buildDirectory.dir("ddl-migrations")

val syncDdlMigrations by tasks.registering(Sync::class) {
    from(rootProject.layout.projectDirectory.dir("sut/src/main/resources/db/migration")) {
        include("*.sql")
    }
    into(ddlMigrationsDir)
}

jooq {
    configuration {
        generator {
            name = "org.jooq.codegen.KotlinGenerator"
            database {
                name = "org.jooq.meta.extensions.ddl.DDLDatabase"
                properties {
                    property {
                        key = "scripts"
                        value = "build/ddl-migrations/*.sql"
                    }
                    property {
                        key = "sort"
                        value = "flyway"
                    }
                    property {
                        key = "unqualifiedSchema"
                        value = "none"
                    }
                    property {
                        key = "defaultNameCase"
                        value = "lower"
                    }
                }
            }
            target {
                packageName = "io.github.sufferhuj.settleflow.db.generated"
                directory = "build/generated-src/jooq/main"
            }
            generate {
                isImmutablePojos = true
                isRecords = true
                isJavaTimeTypes = true
                isKotlinNotNullPojoAttributes = true
                isKotlinNotNullRecordAttributes = true
            }
        }
    }
}

tasks.named("jooqCodegen") {
    dependsOn(syncDdlMigrations)
    inputs.files(syncDdlMigrations).withPathSensitivity(PathSensitivity.RELATIVE)
}

sourceSets {
    main {
        kotlin.srcDir(tasks.named("jooqCodegen"))
    }
}
