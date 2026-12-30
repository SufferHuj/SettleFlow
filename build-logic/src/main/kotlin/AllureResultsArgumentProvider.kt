import org.gradle.api.file.Directory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Internal
import org.gradle.process.CommandLineArgumentProvider

/**
 * Configuration-cache-safe provider passing Allure results directory to JUnit test JVMs
 * without capturing the enclosing Gradle script instance.
 */
class AllureResultsArgumentProvider(
    @get:Internal
    val resultsDir: Provider<Directory>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> =
        listOf("-Dallure.results.directory=${resultsDir.get().asFile.absolutePath}")
}
