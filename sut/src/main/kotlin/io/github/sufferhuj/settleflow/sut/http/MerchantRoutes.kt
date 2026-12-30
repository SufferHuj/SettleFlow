package io.github.sufferhuj.settleflow.sut.http

import io.github.sufferhuj.settleflow.sut.db.DatabaseFactory
import io.github.sufferhuj.settleflow.sut.domain.ApiException
import io.github.sufferhuj.settleflow.sut.domain.CreateMerchantRequest
import io.github.sufferhuj.settleflow.sut.domain.MerchantRecord
import io.github.sufferhuj.settleflow.sut.domain.apiRequire
import io.github.sufferhuj.settleflow.sut.repo.MerchantRepository
import io.github.sufferhuj.settleflow.sut.repo.toResponse
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import java.math.BigDecimal
import java.sql.SQLException
import java.time.Instant
import java.util.UUID

private const val MAX_BPS = 10_000
private const val PG_UNIQUE_VIOLATION = "23505"
private const val HTTP_BAD_REQUEST = 400
private const val HTTP_NOT_FOUND = 404
private const val HTTP_CONFLICT = 409

fun Route.merchantRoutes(db: DatabaseFactory) {
    route("/api/v1/merchants") {
        post {
            val req = call.receive<CreateMerchantRequest>()
            val record = validateAndBuildMerchant(req)
            val created = insertMerchantOrConflict(db, record)
            call.respond(HttpStatusCode.Created, created)
        }

        get {
            val (page, pageSize) = RequestParams.pagination(call)
            val response = db.inTransaction { conn -> MerchantRepository.list(conn, page, pageSize) }
            call.respond(HttpStatusCode.OK, response)
        }

        get("/{merchantId}") {
            val id = RequestParams.uuidParam(call, "merchantId")
            val merchant =
                db.inTransaction { conn -> MerchantRepository.findById(conn, id)?.toResponse() }
                    ?: throw ApiException(HTTP_NOT_FOUND, "MERCHANT_NOT_FOUND", "Merchant $id not found")
            call.respond(HttpStatusCode.OK, merchant)
        }

        delete("/{merchantId}") {
            val id = RequestParams.uuidParam(call, "merchantId")
            val deleted = db.inTransaction { conn -> MerchantRepository.deleteById(conn, id) }
            apiRequire(deleted, HTTP_NOT_FOUND, "MERCHANT_NOT_FOUND", "Merchant $id not found")
            call.respond(HttpStatusCode.NoContent)
        }
    }
}

private fun insertMerchantOrConflict(
    db: DatabaseFactory,
    record: MerchantRecord,
) = try {
    db.inTransaction { conn -> MerchantRepository.insert(conn, record).toResponse() }
} catch (ex: SQLException) {
    if (ex.sqlState == PG_UNIQUE_VIOLATION) {
        throw ApiException(HTTP_CONFLICT, "MERCHANT_EXISTS", "Merchant code ${record.code} already exists", ex)
    }
    throw ex
}

private fun validateAndBuildMerchant(req: CreateMerchantRequest): MerchantRecord {
    val code = req.code.trim()
    val name = req.name.trim()
    apiRequire(code.isNotEmpty() && name.isNotEmpty(), HTTP_BAD_REQUEST, "VALIDATION_ERROR", "code/name required")
    apiRequire(
        req.interchangeBps in 0..MAX_BPS && req.rollingReserveBps in 0..MAX_BPS,
        HTTP_BAD_REQUEST,
        "VALIDATION_ERROR",
        "BPS fields must be in 0..10000",
    )
    apiRequire(req.fixedFeeMinor >= 0, HTTP_BAD_REQUEST, "VALIDATION_ERROR", "fixedFeeMinor must be >= 0")
    val payoutThreshold = parseNonNegativeDecimal(req.payoutThreshold, "payoutThreshold")
    val highValueThreshold = parseNonNegativeDecimal(req.highValueThreshold, "highValueThreshold")
    val now = Instant.now()
    return MerchantRecord(
        id = UUID.randomUUID(),
        code = code,
        name = name,
        currency = req.currency,
        interchangeBps = req.interchangeBps,
        fixedFeeMinor = req.fixedFeeMinor,
        rollingReserveBps = req.rollingReserveBps,
        payoutThreshold = payoutThreshold,
        highValueThreshold = highValueThreshold,
        createdAt = now,
        updatedAt = now,
    )
}

private fun parseNonNegativeDecimal(
    raw: String,
    field: String,
): BigDecimal {
    val parsed =
        raw.toBigDecimalOrNull()
            ?: throw ApiException(HTTP_BAD_REQUEST, "VALIDATION_ERROR", "$field must be a valid decimal")
    apiRequire(parsed >= BigDecimal.ZERO, HTTP_BAD_REQUEST, "VALIDATION_ERROR", "$field must be >= 0")
    return parsed
}
