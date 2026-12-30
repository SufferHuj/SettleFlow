package io.github.sufferhuj.settleflow.suites.allure

data object Epics {
    const val PLATFORM_INFRA = "SettleFlow Platform & Infrastructure"
    const val API_AND_GOVERNANCE = "Settlement API & Governance"
    const val CLEARING_RECONCILIATION = "Kafka Clearing & Reconciliation"
    const val SETTLEMENT_LEDGER = "Financial Settlement & Reporting"
    const val RESILIENCE_CONCURRENCY = "Resilience & Concurrency"
}

data object Features {
    const val HEALTH_AND_READINESS = "Health, OpenAPI & Dependencies"
    const val READ_ONLY_DB_GUARD = "Read-Only Database Enforcement"
    const val MERCHANTS_AND_PAGINATION = "Merchants CRUD & Pagination"
    const val OPENAPI_CONTRACT = "OpenAPI 3.0.3 Contract Validation"
    const val RBAC_AND_DUAL_CONTROL = "RBAC & Dual Control (4-Eyes)"
    const val IDEMPOTENCY = "Approval Idempotency"
    const val INGESTION_AND_GATE = "Out-of-Order Ingestion & Gate"
    const val MATCHING_ENGINE = "Acquirer vs Ledger Matching"
    const val IMMUTABILITY_AND_AUDIT = "SETTLED Immutability & Audit Log"
    const val MULTI_CURRENCY_CALCULATION = "Multi-Currency Settlement Oracle"
    const val DISPUTES_AND_RECALCULATION = "Discrepancy Cases & Recalculation"
    const val REPORT_EXPORTS = "XLSX & CSV Settlement Exports"
    const val CASE_TRACKER_FAULTS = "WireMock Fault Injection & Rollback"
    const val CONCURRENCY_BARRIERS = "Coroutine Barrier Race Conditions"
}

data object Stories {
    const val SMOKE_PROBES = "Infrastructure Readiness Probes"
    const val RO_GUARD_NEGATIVE = "SQLSTATE 25006 / 42501 Enforcement"
    const val MERCHANT_LIFECYCLE = "Merchant Create, Read, List & Delete"
    const val PAGINATION_BOUNDARIES = "Pagination Bounds (1..50) & Filtering"
    const val SCHEMA_CONFORMANCE = "Request & Response Schema Conformance"
    const val ROLE_ENFORCEMENT = "Role & Header Authorization"
    const val DUAL_CONTROL_SELF_APPROVAL = "High-Value Self-Approval Rejection"
    const val IDEMPOTENCY_REPLAY = "Idempotency-Key Replay & Conflict"
    const val NEGATIVE_ERRORS = "Deterministic 400 / 404 / 409 Errors"
    const val OUT_OF_ORDER_GATE = "BatchClosed Before Clearing Events"
    const val GATE_FAILURE_RECOVERY = "GATE_FAILED & Re-Seal Recovery"
    const val FIVE_MATCH_OUTCOMES = "All Five Reconciliation Match Classes"
    const val DEDUP_AND_UPSERT = "Kafka Dedup & Fresh updatedAt Upsert"
    const val SETTLED_IMMUTABILITY = "Post-Settlement Mutation Rejection"
    const val CURRENCY_ROUNDING = "USD/EUR (2dp) & JPY (0dp) HALF_EVEN"
    const val FEE_RESERVE_PAYOUT = "Interchange, Reserve & Payout Decisions"
    const val CASE_EXCLUSION_RESOLUTION = "OPEN Exclusion & ADJUST/WRITE_OFF"
    const val XLSX_AND_CSV_EXPORTS = "Async XLSX & Sync CSV Verification"
    const val UPSTREAM_ROLLBACK = "502/503/Timeout ACID Rollback & Recovery"
    const val CASE_RACE = "Concurrent Duplicate Case Creation"
    const val KAFKA_STORM = "Concurrent Duplicate Kafka Clearing"
    const val APPROVE_RACE = "Concurrent Batch Approval Serialization"
}

data object Layers {
    const val SMOKE = "smoke"
    const val API = "api"
    const val KAFKA = "kafka"
    const val SETTLEMENT = "settlement"
    const val FAULTS = "faults"
    const val CONCURRENCY = "concurrency"
}

data object Owners {
    const val SETTLEFLOW_QA = "settleflow-qa"
}

data object SuiteTags {
    const val SMOKE = "smoke"
    const val API = "api"
    const val KAFKA = "kafka"
    const val SETTLEMENT = "settlement"
    const val FAULTS = "faults"
    const val CONCURRENCY = "concurrency"
}
