plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
}

dependencies {
    api(libs.bundles.jackson)
}
