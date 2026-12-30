package io.github.sufferhuj.settleflow.sut.config

data class SutConfig(
    val serverPort: Int,
    val jdbcUrl: String,
    val dbUser: String,
    val dbPassword: String,
    val kafkaBootstrapServers: String,
    val kafkaEnabled: Boolean,
    val kafkaGroupId: String,
    val caseTrackerUrl: String,
    val caseTrackerTimeoutMs: Long,
) {
    companion object {
        private const val DEFAULT_PORT = 8080
        private const val DEFAULT_TIMEOUT_MS = 3_000L

        fun fromEnv(env: Map<String, String> = System.getenv()): SutConfig =
            SutConfig(
                serverPort = env["PORT"]?.toIntOrNull() ?: DEFAULT_PORT,
                jdbcUrl = env["JDBC_URL"] ?: "jdbc:postgresql://localhost:5432/settleflow",
                dbUser = env["DB_USER"] ?: "settleflow_app",
                dbPassword = env["DB_PASSWORD"] ?: "change_me_local_app",
                kafkaBootstrapServers = env["KAFKA_BOOTSTRAP_SERVERS"] ?: "localhost:9092",
                kafkaEnabled = env["KAFKA_ENABLED"]?.toBooleanStrictOrNull() ?: true,
                kafkaGroupId = env["KAFKA_GROUP_ID"] ?: "settleflow-service",
                caseTrackerUrl = env["CASE_TRACKER_URL"] ?: "http://localhost:8089",
                caseTrackerTimeoutMs = env["CASE_TRACKER_TIMEOUT_MS"]?.toLongOrNull() ?: DEFAULT_TIMEOUT_MS,
            )
    }
}
