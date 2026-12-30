plugins {
    id("settleflow.kotlin-base")
    id("settleflow.quality")
    id("settleflow.test-suite")
    application
}

application {
    mainClass.set("io.github.sufferhuj.settleflow.oracle.cli.OracleCliKt")
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    standardInput = System.`in`
}

dependencies {
    implementation(libs.jackson.module.kotlin)
}
