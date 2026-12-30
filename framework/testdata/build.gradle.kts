plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
}

dependencies {
    api(projects.framework.core)
    api(projects.framework.models)
    api(projects.framework.clients)
    api(projects.framework.messaging)
    api(libs.datafaker)
    testImplementation(libs.ktor.client.mock)
}
