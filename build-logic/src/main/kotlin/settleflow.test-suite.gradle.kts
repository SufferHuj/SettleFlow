import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.gradle.api.tasks.testing.logging.TestLogEvent

plugins {
    id("settleflow.kotlin-base")
}

private val catalog = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    add("testImplementation", platform(catalog.findLibrary("junit-bom").get()))
    add("testImplementation", catalog.findLibrary("junit-jupiter").get())
    add("testImplementation", catalog.findLibrary("junit-jupiter-params").get())
    add("testRuntimeOnly", catalog.findLibrary("junit-platform-launcher").get())
    add("testImplementation", catalog.findLibrary("kotest-assertions-core").get())
    add("testImplementation", catalog.findLibrary("kotlinx-coroutines-test").get())
}

private val allureResultsDir = rootProject.layout.buildDirectory.dir("allure-results")
private val includeTagsProp = providers.gradleProperty("includeTags")
private val excludeTagsProp = providers.gradleProperty("excludeTags")

tasks.withType<Test>().configureEach {
    workingDir = rootDir
    useJUnitPlatform {
        includeTagsProp.orNull
            ?.split(",")
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            ?.takeIf(List<String>::isNotEmpty)
            ?.let { tags -> includeTags(*tags.toTypedArray()) }
        excludeTagsProp.orNull
            ?.split(",")
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            ?.takeIf(List<String>::isNotEmpty)
            ?.let { tags -> excludeTags(*tags.toTypedArray()) }
    }
    jvmArgumentProviders.add(AllureResultsArgumentProvider(allureResultsDir))
    testLogging {
        events(TestLogEvent.FAILED, TestLogEvent.SKIPPED)
        exceptionFormat = TestExceptionFormat.FULL
        showStandardStreams = false
    }
}
