plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
}

dependencies {
    api(projects.framework.core)
    api(projects.framework.models)
    api(libs.swagger.request.validator.core)
    testImplementation(libs.ktor.client.mock)
}
