plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
}

dependencies {
    api(projects.framework.core)
    api(projects.framework.models)
    api(libs.kafka.clients)
    api(libs.awaitility.kotlin)
}
