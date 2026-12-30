# SettleFlow Architecture Guide

[README (EN)](../README.md) | [README (RU)](../README.ru.md) · [Progress Log](PROGRESS.md) · [AI-QA Plugin](../ai-qa/README.md)

This document details the module boundaries, runtime stand topology, domain state machine, financial oracle design, read-only database guardrails, HTTP resilience policy, and coroutine-safe Allure propagation of **SettleFlow**.

---

## 1. Module Dependency Graph (Strict DAG)

The framework enforces an acyclic Gradle graph with `TYPESAFE_PROJECT_ACCESSORS` and `STABLE_CONFIGURATION_CACHE`. The `:sut` module is completely isolated — no `framework/*` module or `:test-suites` depends on `:sut`.

```mermaid
graph BT
    core["framework:core"]
    models["framework:models"]
    oracle["framework:oracle"]
    clients["framework:clients"]
    db["framework:database"]
    msg["framework:messaging"]
    data["framework:testdata"]
    tests["test-suites"]
    sut["sut (isolated Docker service)"]

    clients --> core
    clients --> models
    db --> core
    msg --> core
    msg --> models
    data --> core
    data --> models
    data --> clients
    data --> msg
    tests --> core
    tests --> models
    tests --> clients
    tests --> db
    tests --> msg
    tests --> data
    tests --> oracle
```

Key Gradle infrastructure:

- [`settings.gradle.kts`](../settings.gradle.kts) — enables `org.gradle.toolchains.foojay-resolver-convention` (`1.0.0`), `FAIL_ON_PROJECT_REPOS`, `STABLE_CONFIGURATION_CACHE`, and `TYPESAFE_PROJECT_ACCESSORS`.
- [`build-logic/`](../build-logic/) — three convention plugins:
  - `settleflow.kotlin-base`: JVM `21` toolchain, `JvmTarget.JVM_21`, `allWarningsAsErrors = true`, `-Xjsr305=strict`, `-jvm-default=no-compatibility`.
  - `settleflow.quality`: Detekt `2.0.0-alpha.8` (`config/detekt/detekt.yml`, `warningsAsErrors: true`, HTML + SARIF reports) and `ktlint-gradle` `14.2.0`. Generated jOOQ sources are excluded from both checks.
  - `settleflow.test-suite`: JUnit 5 BOM (`5.14.5`), Kotest (`6.3.0`), `kotlinx-coroutines-test`, `-PincludeTags` / `-PexcludeTags` filtering, and `AllureResultsArgumentProvider` writing into root `build/allure-results/`.
- **Offline jOOQ codegen** ([`framework/database/build.gradle.kts`](../framework/database/build.gradle.kts)): `syncDdlMigrations` copies [`V1__init_schema.sql`](../sut/src/main/resources/db/migration/V1__init_schema.sql) into `build/ddl-migrations/` with `PathSensitivity.RELATIVE`, and `DDLDatabase` generates **32 immutable Kotlin files across 9 tables** with zero live database connection needed.

---

## 2. Docker Stand Topology

Defined in [`docker/docker-compose.yml`](../docker/docker-compose.yml) and managed via [`scripts/sut.sh`](../scripts/sut.sh) / [`scripts/sut.ps1`](../scripts/sut.ps1).

```mermaid
flowchart TB
    subgraph Runner["Kotlin QA Runner (JUnit 5 + Coroutines + Kotest + Allure)"]
        Suites["test-suites (6 layers, 52 E2E tests)"]
        Oracle["framework:oracle (BigDecimal)"]
        Clients["framework:clients (Ktor CIO)"]
        DB["framework:database (jOOQ RO)"]
        Msg["framework:messaging (Kafka producer)"]
    end

    subgraph Stand["Docker Compose Stand (docker/docker-compose.yml)"]
        SUT["settleflow-service (:8080, Ktor Netty, non-root JRE 21)"]
        PG["postgres:16-alpine (host :5434 -> :5432)"]
        Kafka["apache/kafka:4.1.0 KRaft (:9092 / :29092)"]
        WM["wiremock/wiremock:3.13.2 (host :8089 -> :8080)"]
    end

    Suites --> Oracle
    Suites --> Clients
    Suites --> DB
    Suites --> Msg

    Clients -->|"REST HTTP + OpenAPI 3.0.3"| SUT
    Clients -->|"__admin mappings & journal"| WM
    Msg -->|"Produce events (3 topics)"| Kafka
    SUT -->|"Consume & commitSync"| Kafka
    SUT -->|"RW app role (Flyway V1)"| PG
    SUT -->|"POST /external/cases (2s timeout)"| WM
    DB -->|"SELECT-only (settleflow_ro)"| PG
```

### Container Hardening & Ports

- **`Dockerfile.sut`** — multi-stage build (`eclipse-temurin:21-jdk-alpine` builder → `eclipse-temurin:21-jre-alpine` runtime) running as non-root user `settleflow` with a `/healthz` container health check.
- **`postgres`** — binds to host port `5434` by default (configurable via `POSTGRES_PORT` in `.env`) to avoid clashing with local PostgreSQL installations. [`01-init-readonly-role.sh`](../docker/postgres-init/01-init-readonly-role.sh) creates `settleflow_ro` with `default_transaction_read_only = on` and `SELECT`-only default privileges.
- **`kafka`** — single-node KRaft broker (no ZooKeeper) exposing `kafka:29092` internally to `settleflow-service` and `localhost:9092` externally to tests.
  - `settleflow.acquirer.clearing.v1` — `CAPTURE`, `REFUND`, `CHARGEBACK` (deduplicated by `(batch_key, payment_ref, event_type)`).
  - `settleflow.acquirer.batch-closed.v1` — `SEALED` / `ABORTED` gate signal with `expectedEventCount` (out-of-order tolerant).
  - `settleflow.ledger.postings.v1` — internal ledger snapshots (`POSTED` / `REVERSED`), upserted only when `updatedAt >= existing.source_updated_at`.
- **`wiremock`** — mounts [`docker/wiremock/mappings/default-create-case.json`](../docker/wiremock/mappings/default-create-case.json) read-only and serves `--global-response-templating`. Fault tests install scoped `matchesJsonPath` stubs per `(batchKey, paymentRef)` and remove them in `FixtureScope` (`NonCancellable`).

### PostgreSQL Schema (9 Tables)

Defined in [`V1__init_schema.sql`](../sut/src/main/resources/db/migration/V1__init_schema.sql):
`merchant`, `settlement_batch`, `acquirer_event`, `ledger_posting`, `reconciliation_item`, `discrepancy_case` (partial unique index while `status = 'OPEN'`), `idempotency_record`, `export_job` (binary `BYTEA` XLSX payload), and append-only `batch_audit_log`.

---

## 3. Batch Reconciliation State Machine

```mermaid
stateDiagram-v2
    [*] --> INGESTING: First clearing or batch-closed event
    INGESTING --> GATE_FAILED: ABORTED or count mismatch
    GATE_FAILED --> GATE_FAILED: Another invalid signal
    GATE_FAILED --> NEEDS_REVIEW: Valid SEALED with unresolved items
    GATE_FAILED --> READY_FOR_APPROVAL: Valid SEALED and all MATCHED
    INGESTING --> NEEDS_REVIEW: Valid SEALED with unresolved items
    INGESTING --> READY_FOR_APPROVAL: Valid SEALED and all MATCHED
    NEEDS_REVIEW --> READY_FOR_APPROVAL: All items resolved & cases closed
    READY_FOR_APPROVAL --> NEEDS_REVIEW: New mismatch or OPEN case
    READY_FOR_APPROVAL --> APPROVED: POST /approve (FINANCE_APPROVER + 4-eyes)
    APPROVED --> APPROVED: Recalc keeps netPayout unchanged & clean
    APPROVED --> READY_FOR_APPROVAL: Recalc changes netPayout
    APPROVED --> NEEDS_REVIEW: Recalc introduces unresolved item / OPEN case
    APPROVED --> SETTLED: POST /settle (FINANCE_APPROVER)
    SETTLED --> [*]: Immutable (late events audited only)
```

### Matching Precedence & Immutability

1. `MATCHED` — both legs exist, event types match, ledger is `POSTED`, and amounts match (`compareTo == 0`).
2. `TYPE_MISMATCH` — event type differs or ledger posting is `REVERSED` (takes precedence over `AMOUNT_MISMATCH`).
3. `AMOUNT_MISMATCH` — both legs exist, types match, ledger is `POSTED`, and amounts differ (`delta = acquirer - ledger`, formatted without trailing zeros in `mismatch_details.delta`).
4. `ACQUIRER_ONLY` — acquirer event without matching ledger posting.
5. `LEDGER_ONLY` — ledger posting without matching acquirer event.
6. Manual API resolutions (`ADJUSTED` / `WRITTEN_OFF`) are protected from Kafka overwrite (`resolution_action IS NULL`) and close open cases on the item while updating `last_adjusted_by`.

### Concurrency Control on `approveBatch`

In [`WorkflowService.kt`](../sut/src/main/kotlin/io/github/sufferhuj/settleflow/sut/service/WorkflowService.kt), `approveBatch` acquires `FOR UPDATE` on the batch row via `loadBatchAndMerchant(conn, batchId, forUpdate = true)` **before** reading `IdempotencyRepository.find(conn, scope, idempotencyKey)`. This ensures 8 concurrent retries sharing an `Idempotency-Key` serialize cleanly and return `8×200` idempotent replays (with `1` `BATCH_APPROVED` audit log entry) instead of racing to `1×200 + 7×409`.

---

## 4. Two-Level Financial Oracle Flow

```mermaid
flowchart LR
    subgraph Level2["Level 2: Clean-Room AI-QA Plugin (ai-qa/)"]
        KB["ai-qa/kb/ (3 domain docs)"]
        Skill["skills/settleflow-oracle/SKILL.md"]
        Examples["ai-qa/examples/ (4 JSON scenarios)"]
    end

    subgraph Level1["Level 1: Deterministic Kotlin Oracle (framework:oracle)"]
        CLI["OracleCli (file / relative path / stdin)"]
        Facade["SettleFlowOracle"]
        M["MatchingOracle"]
        D["DiscrepancyRecalculationOracle"]
        F["FeeAndReserveOracle"]
        P["PayoutAndControlOracle"]
    end

    Tests["test-suites (E2E parity checks)"]

    KB --> Skill
    Examples --> CLI
    Skill -->|"Invokes JSON CLI (no mental math)"| CLI
    CLI --> Facade
    Tests -->|"Direct Kotlin API (0 ms, no LLM)"| Facade
    Facade --> M --> D --> F --> P
```

- **Currency precision & rounding**: `USD` (`2`), `EUR` (`2`), `JPY` (`0`); intermediate calculations run at `scale = 6` with `RoundingMode.HALF_EVEN` when dividing by `10000`; `netPayout` is rounded **once** at the output stage from unrounded `scale = 6` intermediates.
- **Rolling reserve base**: `max(0, grossCaptured - totalRefunds) * rollingReserveBps / 10000` (chargebacks excluded from reserve base).
- **Payout routing & 4-eyes**: evaluates rounded `netPayout` (`>= payoutThreshold` → `PAYOUT_SCHEDULED`; `0 <= netPayout < payoutThreshold` → `CARRIED_FORWARD`; `< 0` → `DEBIT_REQUIRED`). `requiresDualControl` uses strict `>` (`abs(netPayout) > highValueThreshold`).
- **`OracleCli` hardening**: strips leading UTF-8 BOM, rejects unknown JSON properties (`FAIL_ON_UNKNOWN_PROPERTIES`), emits plain decimal JSON numbers (`WRITE_BIGDECIMAL_AS_PLAIN`, zero scientific notation), and accepts relative paths or piped `stdin` cleanly under `STABLE_CONFIGURATION_CACHE`.

---

## 5. Triple Read-Only PostgreSQL Guardrail

Implemented across [`01-init-readonly-role.sh`](../docker/postgres-init/01-init-readonly-role.sh), [`ReadOnlyDatabase.kt`](../framework/database/src/main/kotlin/io/github/sufferhuj/settleflow/database/ReadOnlyDatabase.kt), [`ReadOnlySqlGuard.kt`](../framework/database/src/main/kotlin/io/github/sufferhuj/settleflow/database/ReadOnlySqlGuard.kt), and [`PostgresSqlLexer.kt`](../framework/database/src/main/kotlin/io/github/sufferhuj/settleflow/database/PostgresSqlLexer.kt):

```mermaid
flowchart TB
    Query["Custom SQL probe / jOOQ read"]
    L1["Layer 1: ReadOnlySqlGuard + PostgresSqlLexer"]
    L2["Layer 2: HikariCP + pgjdbc readOnly + withRollbackGuard"]
    L3["Layer 3: PostgreSQL role settleflow_ro"]
    Result["Read-only SELECT result"]

    Query -->|"Custom SQL string"| L1
    L1 -->|"Rejects DML/DDL, stacked ';', SELECT INTO, FOR UPDATE, admin fns"| L2
    Query -->|"Typed jOOQ DSL"| L2
    L2 -->|"isReadOnly=true, isAutoCommit=false, statement_timeout=15s, always rollback"| L3
    L3 -->|"default_transaction_read_only=on, SELECT-only grants"| Result
```

Smoke tests prove all three layers live against PostgreSQL:
- `current_user` equals `POSTGRES_RO_USER` (`settleflow_ro`) and `has_table_privilege(current_user, 'merchant', 'INSERT')` is `false`.
- Direct `INSERT` / `CREATE TABLE` bypassing the lexical guard are rejected by PostgreSQL with `SQLSTATE 25006` / `42501`.
- 52 unit tests in `framework:database` cover `PostgresSqlLexer` / `ReadOnlySqlGuard` evasion vectors (quoted identifiers, dollar-quoting, comments, CTE mutations, admin/sequence functions) and rollback semantics.

---

## 6. Coroutine-Safe Allure Step Propagation & Secret Redaction

Allure's default `AllureLifecycle.threadContext` relies on `ThreadLocal`, which breaks when Ktor CIO suspends and resumes on a different worker thread. [`CoroutineStep.kt`](../framework/core/src/main/kotlin/io/github/sufferhuj/settleflow/core/CoroutineStep.kt) solves this with `CoroutineStepElement : ThreadContextElement<SavedThreadState?>`.

```mermaid
sequenceDiagram
    participant T1 as Test Thread (JUnit)
    participant EL as CoroutineStepElement
    participant W as Ktor CIO / Dispatchers.IO Worker
    participant AL as AllureLifecycle.threadContext

    T1->>AL: captureAllureContext() snapshots active stack
    T1->>EL: launch/async with step(...) context
    W->>EL: updateThreadContext()
    EL->>AL: replaceStack(captured stepStack)
    W->>W: Execute HTTP call + attach redacted exchange
    W->>EL: restoreThreadContext()
    EL->>AL: restore previous worker stack
```

- **Failure classification**: `AssertionError` marks the Allure step `FAILED` (red); unexpected `Throwable` marks it `BROKEN` (yellow).
- **Redaction**: [`SecretRedactor.kt`](../framework/core/src/main/kotlin/io/github/sufferhuj/settleflow/core/SecretRedactor.kt) scrubs sensitive headers, URL credentials, `Bearer`/`Basic`/`token` schemes, key-value strings, step parameter values, and nested JSON `ObjectNode`/`ArrayNode`/`TextNode` entries while preserving numeric JSON nodes untouched.
- **HTTP safety** ([`KtorClientFactory.kt`](../framework/core/src/main/kotlin/io/github/sufferhuj/settleflow/core/KtorClientFactory.kt)):
  - `executePrepared` streams responses and cancels the channel as soon as `Content-Length` or read bytes exceed `maxResponseBytes` (`16 MiB` default), preventing unbounded buffering.
  - Automatic retries apply strictly to `GET`, `HEAD`, and `OPTIONS` on `502`, `503`, `504`, or `IOException` — never `POST`, `DELETE`, or `500`.
  - One shared CIO `HttpClient` per host (`SettleFlowApiBase` for SettleFlow API, separate client for `WireMockAdminClient`), closed via JVM shutdown hook.
