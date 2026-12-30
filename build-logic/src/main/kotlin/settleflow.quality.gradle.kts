plugins {
    id("dev.detekt")
    id("org.jlleitschuh.gradle.ktlint")
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    parallel = true
    config.setFrom(rootProject.layout.projectDirectory.file("config/detekt/detekt.yml"))
    source.setFrom(
        files(
            "src/main/kotlin",
            "src/test/kotlin",
        ),
    )
}

tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
    exclude("**/generated/**")
    exclude("**/jooq/**")
    reports {
        checkstyle.required.set(false)
        html.required.set(true)
        sarif.required.set(true)
    }
}

ktlint {
    ignoreFailures.set(false)
    outputToConsole.set(true)
    filter {
        exclude("**/generated/**")
        exclude("**/jooq/**")
        exclude { element -> element.file.path.contains("${File.separator}build${File.separator}") }
    }
}
