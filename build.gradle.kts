plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint)
    alias(libs.plugins.jooq.codegen) apply false
}

ktlint {
    ignoreFailures.set(false)
    outputToConsole.set(true)
    filter {
        exclude { element -> element.file.path.contains("${File.separator}build${File.separator}") }
    }
}

val qualityGate =
    tasks.register("qualityGate") {
        group = "verification"
        description = "Runs Detekt (with type resolution on main & test) and ktlint checks across all modules."
        dependsOn("ktlintKotlinScriptCheck")
    }

val verifyUnit =
    tasks.register("verifyUnit") {
        group = "verification"
        description = "Runs static analysis and all fast unit tests (without Docker SUT)."
        dependsOn(qualityGate)
    }

tasks.register<Delete>("cleanAllure") {
    group = "verification"
    description = "Removes local Allure results and generated report directories."
    delete(
        layout.buildDirectory.dir("allure-results"),
        layout.projectDirectory.dir("allure-results"),
        layout.projectDirectory.dir("allure-report"),
    )
}

subprojects {
    pluginManager.withPlugin("settleflow.quality") {
        qualityGate.configure {
            dependsOn("${this@subprojects.path}:detektMain")
            dependsOn("${this@subprojects.path}:detektTest")
            dependsOn("${this@subprojects.path}:ktlintCheck")
        }
    }
    pluginManager.withPlugin("settleflow.test-suite") {
        if (this@subprojects.path != ":test-suites") {
            verifyUnit.configure {
                dependsOn("${this@subprojects.path}:test")
            }
        }
    }
}
