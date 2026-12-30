plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
    application
}

application {
    mainClass.set("io.github.sufferhuj.settleflow.oracle.cli.OracleCliKt")
}

dependencies {
    api(libs.bundles.jackson)
}
