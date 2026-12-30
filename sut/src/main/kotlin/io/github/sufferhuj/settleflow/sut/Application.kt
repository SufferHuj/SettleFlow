package io.github.sufferhuj.settleflow.sut

import io.github.sufferhuj.settleflow.sut.config.SutConfig
import io.github.sufferhuj.settleflow.sut.db.DatabaseFactory
import io.github.sufferhuj.settleflow.sut.domain.HealthResponse
import io.github.sufferhuj.settleflow.sut.domain.JsonSupport
import io.github.sufferhuj.settleflow.sut.http.batchRoutes
import io.github.sufferhuj.settleflow.sut.http.configureErrorHandling
import io.github.sufferhuj.settleflow.sut.http.merchantRoutes
import io.github.sufferhuj.settleflow.sut.kafka.KafkaConsumerRunner
import io.github.sufferhuj.settleflow.sut.service.CaseTrackerClient
import io.github.sufferhuj.settleflow.sut.service.ExportService
import io.github.sufferhuj.settleflow.sut.service.ReconciliationService
import io.github.sufferhuj.settleflow.sut.service.WorkflowService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.jackson.JacksonConverter
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.slf4j.event.Level

@Suppress("InjectDispatcher")
fun main() {
    val config = SutConfig.fromEnv()
    val db = DatabaseFactory(config)
    db.migrate()

    val ioDispatcher = Dispatchers.IO
    val reconciliationService = ReconciliationService()
    val caseTrackerClient = CaseTrackerClient(config)
    val workflowService = WorkflowService(db, reconciliationService, caseTrackerClient)
    val exportService = ExportService(db, ioDispatcher)
    val kafkaRunner = KafkaConsumerRunner(config, db, reconciliationService, ioDispatcher)
    kafkaRunner.start()

    embeddedServer(Netty, host = "0.0.0.0", port = config.serverPort) {
        monitor.subscribe(ApplicationStopped) {
            kafkaRunner.close()
            exportService.close()
            caseTrackerClient.close()
            db.close()
        }
        settleFlowModule(config, db, workflowService, exportService, ioDispatcher)
    }.start(wait = true)
}

fun Application.settleFlowModule(
    config: SutConfig,
    db: DatabaseFactory,
    workflowService: WorkflowService,
    exportService: ExportService,
    ioDispatcher: CoroutineDispatcher,
) {
    val openApiYaml =
        checkNotNull(object {}.javaClass.getResourceAsStream("/openapi/openapi.yaml")) {
            "Missing /openapi/openapi.yaml resource"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    install(DefaultHeaders)
    install(CallLogging) { level = Level.INFO }
    install(ContentNegotiation) {
        register(ContentType.Application.Json, JacksonConverter(JsonSupport.mapper))
    }
    configureErrorHandling()

    routing {
        get("/healthz") {
            val dbOk = db.isHealthy()
            val status = if (dbOk) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
            call.respond(
                status,
                HealthResponse(
                    status = if (dbOk) "UP" else "DOWN",
                    database = if (dbOk) "UP" else "DOWN",
                    kafkaConfigured = config.kafkaEnabled,
                ),
            )
        }
        get("/openapi.yaml") {
            call.respondText(openApiYaml, ContentType("application", "yaml"), HttpStatusCode.OK)
        }
        merchantRoutes(db)
        batchRoutes(db, workflowService, exportService, ioDispatcher)
    }
}
