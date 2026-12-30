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

val generatedJooqDir = layout.buildDirectory.dir("generated-src/jooq/main")
val ddlMigrationsDir = layout.buildDirectory.dir("ddl-migrations")

val syncDdlMigrations by tasks.registering(Sync::class) {
    from(layout.projectDirectory.dir("../../sut/src/main/resources/db/migration")) {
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
                directory = generatedJooqDir.get().asFile.absolutePath
            }
            generate {
                isImmutablePojos = true
                isRecords = true
                isJavaTimeTypes = true
            }
        }
    }
}

sourceSets {
    main {
        kotlin.srcDir(generatedJooqDir)
    }
}

tasks.named("jooqCodegen") {
    dependsOn(syncDdlMigrations)
    inputs.dir(ddlMigrationsDir)
}

tasks
    .matching { task ->
        task.name == "compileKotlin" ||
            task.name == "detektMain" ||
            task.name.startsWith("runKtlint")
    }.configureEach {
        if (name != "runKtlintCheckOverKotlinScripts" && name != "runKtlintFormatOverKotlinScripts") {
            dependsOn(tasks.named("jooqCodegen"))
        }
    }
