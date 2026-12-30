package io.github.sufferhuj.settleflow.sut.service

import io.github.sufferhuj.settleflow.sut.db.DatabaseFactory
import io.github.sufferhuj.settleflow.sut.domain.ActorRole
import io.github.sufferhuj.settleflow.sut.domain.ApiException
import io.github.sufferhuj.settleflow.sut.domain.BatchRecord
import io.github.sufferhuj.settleflow.sut.domain.BatchResponse
import io.github.sufferhuj.settleflow.sut.domain.BatchStatus
import io.github.sufferhuj.settleflow.sut.domain.CaseRecord
import io.github.sufferhuj.settleflow.sut.domain.CaseResponse
import io.github.sufferhuj.settleflow.sut.domain.CaseStatus
import io.github.sufferhuj.settleflow.sut.domain.CreateCaseRequest
import io.github.sufferhuj.settleflow.sut.domain.ItemRecord
import io.github.sufferhuj.settleflow.sut.domain.JsonSupport
import io.github.sufferhuj.settleflow.sut.domain.MatchStatus
import io.github.sufferhuj.settleflow.sut.domain.MerchantRecord
import io.github.sufferhuj.settleflow.sut.domain.ResolutionAction
import io.github.sufferhuj.settleflow.sut.domain.ResolveItemRequest
import io.github.sufferhuj.settleflow.sut.domain.apiRequire
import io.github.sufferhuj.settleflow.sut.repo.AuditRepository
import io.github.sufferhuj.settleflow.sut.repo.BatchRepository
import io.github.sufferhuj.settleflow.sut.repo.CaseAndExportRepository
import io.github.sufferhuj.settleflow.sut.repo.EventAndItemRepository
import io.github.sufferhuj.settleflow.sut.repo.IdempotencyRepository
import io.github.sufferhuj.settleflow.sut.repo.ItemResolutionUpdate
import io.github.sufferhuj.settleflow.sut.repo.MerchantRepository
import io.github.sufferhuj.settleflow.sut.repo.toResponse
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import java.security.MessageDigest
import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.util.UUID

class WorkflowService(
    private val db: DatabaseFactory,
    private val reconciliationService: ReconciliationService,
    private val caseTrackerClient: CaseTrackerClient,
) {
    fun openCase(
        batchId: UUID,
        itemId: UUID,
        actorId: String,
        request: CreateCaseRequest,
    ): CaseResponse {
        val reason = request.reasonCode.trim()
        apiRequire(reason.isNotEmpty(), HTTP_BAD_REQUEST, "VALIDATION_ERROR", "reasonCode must not be blank")
        return try {
            db.inTransaction { conn -> openCaseTx(conn, batchId, itemId, actorId, reason, request.notes) }
        } catch (ex: SQLException) {
            if (ex.sqlState == PG_UNIQUE_VIOLATION) {
                throw ApiException(HTTP_CONFLICT, "DUPLICATE_CASE", "Open case already exists for $reason", ex)
            }
            throw ex
        }
    }

    private fun openCaseTx(
        conn: Connection,
        batchId: UUID,
        itemId: UUID,
        actorId: String,
        reason: String,
        notes: String,
    ): CaseResponse {
        val (batch, merchant) = loadBatchAndMerchant(conn, batchId, forUpdate = true)
        apiRequire(
            batch.status != BatchStatus.SETTLED,
            HTTP_CONFLICT,
            "INVALID_BATCH_STATE",
            "Batch $batchId is SETTLED",
        )
        val item = loadItem(conn, batchId, itemId)
        apiRequire(item.matchStatus != MatchStatus.MATCHED, HTTP_CONFLICT, "INVALID_ITEM_STATE", "Item is MATCHED")
        apiRequire(
            !CaseAndExportRepository.hasOpenCase(conn, itemId, reason),
            HTTP_CONFLICT,
            "DUPLICATE_CASE",
            "Open case already exists for $reason",
        )
        val external = runBlocking { caseTrackerClient.registerCase(batch.batchKey, item.paymentRef, reason, notes) }
        val record =
            CaseAndExportRepository.insertCase(
                conn,
                CaseRecord(
                    id = UUID.randomUUID(),
                    batchId = batchId,
                    itemId = itemId,
                    reasonCode = reason,
                    status = CaseStatus.OPEN,
                    externalCaseId = external.caseId,
                    externalCaseUrl = external.caseUrl,
                    notes = notes,
                    openedBy = actorId,
                    closedBy = null,
                    createdAt = Instant.now(),
                    closedAt = null,
                ),
            )
        reconciliationService.recalculateExistingBatch(conn, batch, merchant)
        AuditRepository.append(
            conn,
            batchId,
            "CASE_OPENED",
            batch.status,
            BatchStatus.NEEDS_REVIEW,
            actorId,
            mapOf("itemId" to itemId.toString(), "caseId" to record.id.toString()),
        )
        return record.toResponse()
    }

    fun resolveItem(
        batchId: UUID,
        itemId: UUID,
        actorId: String,
        request: ResolveItemRequest,
    ): BatchResponse =
        db.inTransaction { conn ->
            val (batch, merchant) = loadBatchAndMerchant(conn, batchId, forUpdate = true)
            apiRequire(
                batch.status != BatchStatus.SETTLED,
                HTTP_CONFLICT,
                "INVALID_BATCH_STATE",
                "Batch $batchId is already SETTLED",
            )
            val item = loadItem(conn, batchId, itemId)
            val (nextItemStatus, effectiveAmount, includeInTotals) = resolveTargetState(item.matchStatus, request)
            EventAndItemRepository.applyResolution(
                conn,
                ItemResolutionUpdate(
                    itemId = itemId,
                    status = nextItemStatus,
                    action = request.action,
                    effectiveAmount = effectiveAmount,
                    effectiveType = item.eventType,
                    includedInTotals = includeInTotals,
                    actorId = actorId,
                ),
            )
            CaseAndExportRepository.closeOpenCasesForItem(conn, itemId, actorId)
            BatchRepository.setLastAdjustedBy(conn, batchId, actorId)
            reconciliationService.recalculateExistingBatch(conn, batch.copy(lastAdjustedBy = actorId), merchant)
            val updated = requireBatch(conn, batchId)
            AuditRepository.append(
                conn,
                batchId,
                "ITEM_RESOLVED",
                batch.status,
                updated.status,
                actorId,
                mapOf("itemId" to itemId.toString(), "action" to request.action.name),
            )
            updated.toResponse()
        }

    fun approveBatch(
        batchId: UUID,
        actorId: String,
        role: ActorRole,
        idempotencyKey: String,
    ): BatchResponse {
        apiRequire(role == ActorRole.FINANCE_APPROVER, HTTP_FORBIDDEN, "FORBIDDEN", "Requires FINANCE_APPROVER role")
        val scope = "approve:$batchId"
        val requestHash = sha256("$batchId|$actorId|${role.name}")

        return db.inTransaction { conn ->
            val stored = IdempotencyRepository.find(conn, scope, idempotencyKey)
            if (stored != null) {
                apiRequire(
                    stored.requestHash == requestHash,
                    HTTP_CONFLICT,
                    "IDEMPOTENCY_CONFLICT",
                    "Idempotency-Key reused with different request parameters",
                )
                return@inTransaction JsonSupport.mapper.readValue(stored.responseBodyJson, BatchResponse::class.java)
            }

            val (batch, merchant) = loadBatchAndMerchant(conn, batchId, forUpdate = true)
            apiRequire(
                batch.status == BatchStatus.READY_FOR_APPROVAL,
                HTTP_CONFLICT,
                "INVALID_BATCH_STATE",
                "Batch must be READY_FOR_APPROVAL, current=${batch.status}",
            )
            val requiresDualControl = batch.netPayout.abs() > merchant.highValueThreshold
            apiRequire(
                !(requiresDualControl && batch.lastAdjustedBy == actorId),
                HTTP_FORBIDDEN,
                "DUAL_CONTROL_VIOLATION",
                "High-value batch adjuster cannot approve the same batch",
            )

            BatchRepository.markApproved(conn, batchId, actorId, Instant.now())
            AuditRepository.append(conn, batchId, "BATCH_APPROVED", batch.status, BatchStatus.APPROVED, actorId)
            val response = requireBatch(conn, batchId).toResponse()
            IdempotencyRepository.insert(
                conn,
                scope,
                idempotencyKey,
                requestHash,
                HTTP_OK,
                JsonSupport.mapper.writeValueAsString(response),
            )
            response
        }
    }

    fun settleBatch(
        batchId: UUID,
        actorId: String,
        role: ActorRole,
    ): BatchResponse {
        apiRequire(role == ActorRole.FINANCE_APPROVER, HTTP_FORBIDDEN, "FORBIDDEN", "Requires FINANCE_APPROVER role")
        return db.inTransaction { conn ->
            val batch = requireBatch(conn, batchId, forUpdate = true)
            apiRequire(
                batch.status == BatchStatus.APPROVED,
                HTTP_CONFLICT,
                "INVALID_BATCH_STATE",
                "Batch must be APPROVED before settlement, current=${batch.status}",
            )
            BatchRepository.markSettled(conn, batchId, Instant.now())
            AuditRepository.append(conn, batchId, "BATCH_SETTLED", batch.status, BatchStatus.SETTLED, actorId)
            requireBatch(conn, batchId).toResponse()
        }
    }

    private fun loadBatchAndMerchant(
        conn: Connection,
        batchId: UUID,
        forUpdate: Boolean = false,
    ): Pair<BatchRecord, MerchantRecord> {
        val batch = requireBatch(conn, batchId, forUpdate)
        val merchant =
            MerchantRepository.findById(conn, batch.merchantId)
                ?: throw ApiException(HTTP_NOT_FOUND, "MERCHANT_NOT_FOUND", "Merchant ${batch.merchantId} not found")
        return batch to merchant
    }

    private fun requireBatch(
        conn: Connection,
        batchId: UUID,
        forUpdate: Boolean = false,
    ): BatchRecord =
        BatchRepository.findById(conn, batchId, forUpdate)
            ?: throw ApiException(HTTP_NOT_FOUND, "BATCH_NOT_FOUND", "Batch $batchId not found")

    private fun loadItem(
        conn: Connection,
        batchId: UUID,
        itemId: UUID,
    ): ItemRecord =
        EventAndItemRepository.findItemById(conn, batchId, itemId)
            ?: throw ApiException(HTTP_NOT_FOUND, "ITEM_NOT_FOUND", "Item $itemId not found")

    private fun resolveTargetState(
        current: MatchStatus,
        request: ResolveItemRequest,
    ): Triple<MatchStatus, BigDecimal?, Boolean> {
        apiRequire(
            current != MatchStatus.MATCHED,
            HTTP_CONFLICT,
            "INVALID_ITEM_STATE",
            "Cannot resolve already MATCHED item",
        )
        return when (request.action) {
            ResolutionAction.ADJUST -> {
                val parsed =
                    request.adjustedAmount?.toBigDecimalOrNull()
                        ?: throw ApiException(
                            HTTP_BAD_REQUEST,
                            "VALIDATION_ERROR",
                            "adjustedAmount is required for ADJUST action",
                        )
                apiRequire(
                    parsed > BigDecimal.ZERO,
                    HTTP_BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "adjustedAmount must be positive",
                )
                Triple(MatchStatus.ADJUSTED, parsed, true)
            }
            ResolutionAction.WRITE_OFF -> Triple(MatchStatus.WRITTEN_OFF, null, false)
        }
    }

    private fun sha256(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val HTTP_OK = 200
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_CONFLICT = 409
        private const val PG_UNIQUE_VIOLATION = "23505"
    }
}
