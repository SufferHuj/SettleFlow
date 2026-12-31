plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
}

dependencies {
    testImplementation(projects.framework.core)
    testImplementation(projects.framework.models)
    testImplementation(projects.framework.oracle)
    testImplementation(projects.framework.clients)
    testImplementation(projects.framework.database)
    testImplementation(projects.framework.messaging)
    testImplementation(projects.framework.testdata)
    testImplementation(platform(libs.allure.bom))
    testImplementation(libs.allure.jupiter)
    testImplementation(libs.poi.ooxml)
}

// The state of the Docker services is not a Gradle input.
tasks.test {
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Requires a live SettleFlow environment") { true }
    mustRunAfter(":cleanAllure")
}
