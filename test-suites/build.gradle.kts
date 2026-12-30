plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
}

dependencies {
    implementation(projects.framework.core)
    implementation(projects.framework.models)
    implementation(projects.framework.oracle)
    implementation(projects.framework.clients)
    implementation(projects.framework.database)
    implementation(projects.framework.messaging)
    implementation(projects.framework.testdata)
    implementation(platform(libs.allure.bom))
    implementation(libs.allure.jupiter)
    implementation(libs.poi.ooxml)
}
