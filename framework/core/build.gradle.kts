plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
}

dependencies {
    api(libs.bundles.ktor.client)
    api(libs.bundles.jackson)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.coroutines.slf4j)
    api(platform(libs.allure.bom))
    api(libs.allure.java.commons)
    api(libs.logback.classic)

    testImplementation(libs.ktor.client.mock)
}
