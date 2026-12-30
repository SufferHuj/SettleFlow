package io.github.sufferhuj.settleflow.sut.http

import io.github.sufferhuj.settleflow.sut.db.DatabaseFactory
import io.github.sufferhuj.settleflow.sut.domain.ApiException
import io.github.sufferhuj.settleflow.sut.domain.BatchStatus
import io.github.sufferhuj.settleflow.sut.domain.CreateCaseRequest
import io.github.sufferhuj.settleflow.sut.domain.MatchStatus
import io.github.sufferhuj.settleflow.sut.domain.ResolveItemRequest
import io.github.sufferhuj.settleflow.sut.domain.apiRequire
import io.github.sufferhuj.settleflow.sut.repo.BatchRepository
import io.github.sufferhuj.settleflow.sut.repo.CaseAndExportRepository
import io.github.sufferhuj.settleflow.sut.repo.EventAndItemRepository
import io.github.sufferhuj.settleflow.sut.repo.toItemResponse
import io.github.sufferhuj.settleflow.sut.repo.toResponse
import io.github.sufferhuj.settleflow.sut.service.ExportService
import io.github.sufferhuj.settleflow.sut.service.WorkflowService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val HTTP_NOT_FOUND = 404

fun Route.batchRoutes(
    db: DatabaseFactory,
    workflowService: WorkflowService,
    exportService: ExportService,
    ioDispatcher: CoroutineDispatcher,
) {
    route("/api/v1/batches") {
        batchReadRoutes(db)
        batchItemRoutes(db, workflowService, ioDispatcher)
        batchLifecycleAndExportRoutes(workflowService, exportService, ioDispatcher)
    }

    route("/api/v1/exports") {
        get("/{exportId}") {
            val exportId = RequestParams.uuidParam(call, "exportId")
            val job = withContext(ioDispatcher) { exportService.getExportJob(exportId) }
            call.respond(HttpStatusCode.OK, job)
        }
        get("/{exportId}/download") {
            val exportId = RequestParams.uuidParam(call, "exportId")
            val (job, bytes) = withContext(ioDispatcher) { exportService.downloadExport(exportId) }
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${job.fileName}\"")
            call.respondBytes(bytes, ContentType.parse(job.contentType), HttpStatusCode.OK)
        }
    }
}

private fun Route.batchReadRoutes(db: DatabaseFactory) {
    get {
        val (page, pageSize) = RequestParams.pagination(call)
        val merchantId = call.request.queryParameters["merchantId"]?.let { RequestParams.parseUuid(it, "merchantId") }
        val status = RequestParams.optionalEnumQuery<BatchStatus>(call, "status")
        val response = db.inTransaction { conn -> BatchRepository.list(conn, merchantId, status, page, pageSize) }
        call.respond(HttpStatusCode.OK, response)
    }

    get("/{batchId}") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val batch =
            db.inTransaction { conn -> BatchRepository.findById(conn, batchId)?.toResponse() }
                ?: throw ApiException(HTTP_NOT_FOUND, "BATCH_NOT_FOUND", "Batch $batchId not found")
        call.respond(HttpStatusCode.OK, batch)
    }

    delete("/{batchId}") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val deleted = db.inTransaction { conn -> BatchRepository.deleteById(conn, batchId) }
        apiRequire(deleted, HTTP_NOT_FOUND, "BATCH_NOT_FOUND", "Batch $batchId not found")
        call.respond(HttpStatusCode.NoContent)
    }

    get("/{batchId}/cases") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val cases =
            db.inTransaction { conn ->
                apiRequire(
                    BatchRepository.findById(conn, batchId) != null,
                    HTTP_NOT_FOUND,
                    "BATCH_NOT_FOUND",
                    "Batch $batchId not found",
                )
                CaseAndExportRepository.listCasesForBatch(conn, batchId)
            }
        call.respond(HttpStatusCode.OK, cases)
    }
}

private fun Route.batchItemRoutes(
    db: DatabaseFactory,
    workflowService: WorkflowService,
    ioDispatcher: CoroutineDispatcher,
) {
    get("/{batchId}/items") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val (page, pageSize) = RequestParams.pagination(call)
        val matchStatus = RequestParams.optionalEnumQuery<MatchStatus>(call, "matchStatus")
        val paymentRef = call.request.queryParameters["paymentRef"]
        val response =
            db.inTransaction { conn ->
                apiRequire(
                    BatchRepository.findById(conn, batchId) != null,
                    HTTP_NOT_FOUND,
                    "BATCH_NOT_FOUND",
                    "Batch $batchId not found",
                )
                EventAndItemRepository.listItemsPaged(conn, batchId, matchStatus, paymentRef, page, pageSize)
            }
        call.respond(HttpStatusCode.OK, response)
    }

    get("/{batchId}/items/{itemId}") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val itemId = RequestParams.uuidParam(call, "itemId")
        val item =
            db.inTransaction { conn ->
                EventAndItemRepository.findItemById(conn, batchId, itemId)?.toItemResponse()
            } ?: throw ApiException(HTTP_NOT_FOUND, "ITEM_NOT_FOUND", "Item $itemId not found")
        call.respond(HttpStatusCode.OK, item)
    }

    post("/{batchId}/items/{itemId}/cases") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val itemId = RequestParams.uuidParam(call, "itemId")
        val actorId = RequestParams.requiredHeader(call, "X-Actor-Id")
        val req = call.receive<CreateCaseRequest>()
        val created = withContext(ioDispatcher) { workflowService.openCase(batchId, itemId, actorId, req) }
        call.respond(HttpStatusCode.Created, created)
    }

    post("/{batchId}/items/{itemId}/resolve") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val itemId = RequestParams.uuidParam(call, "itemId")
        val actorId = RequestParams.requiredHeader(call, "X-Actor-Id")
        RequestParams.actorRole(call)
        val req = call.receive<ResolveItemRequest>()
        val updated = withContext(ioDispatcher) { workflowService.resolveItem(batchId, itemId, actorId, req) }
        call.respond(HttpStatusCode.OK, updated)
    }
}

private fun Route.batchLifecycleAndExportRoutes(
    workflowService: WorkflowService,
    exportService: ExportService,
    ioDispatcher: CoroutineDispatcher,
) {
    post("/{batchId}/approve") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val actorId = RequestParams.requiredHeader(call, "X-Actor-Id")
        val role = RequestParams.actorRole(call)
        val idempotencyKey = RequestParams.requiredHeader(call, "Idempotency-Key")
        val approved =
            withContext(ioDispatcher) { workflowService.approveBatch(batchId, actorId, role, idempotencyKey) }
        call.respond(HttpStatusCode.OK, approved)
    }

    post("/{batchId}/settle") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val actorId = RequestParams.requiredHeader(call, "X-Actor-Id")
        val role = RequestParams.actorRole(call)
        val settled = withContext(ioDispatcher) { workflowService.settleBatch(batchId, actorId, role) }
        call.respond(HttpStatusCode.OK, settled)
    }

    post("/{batchId}/exports") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val job = withContext(ioDispatcher) { exportService.triggerXlsxExport(batchId) }
        call.respond(HttpStatusCode.Accepted, job)
    }

    get("/{batchId}/summary.csv") {
        val batchId = RequestParams.uuidParam(call, "batchId")
        val (fileName, csv) = withContext(ioDispatcher) { exportService.buildCsvSummary(batchId) }
        call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$fileName\"")
        call.respondText(csv, ContentType.Text.CSV, HttpStatusCode.OK)
    }
}
