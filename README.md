# SettleFlow QA Automation Framework

[![CI](https://github.com/SufferHuj/SettleFlow/actions/workflows/ci.yml/badge.svg)](https://github.com/SufferHuj/SettleFlow/actions/workflows/ci.yml)
[![Allure Report](https://img.shields.io/badge/Allure%20Report-GitHub%20Pages-blue?logo=qameta)](https://sufferhuj.github.io/SettleFlow/)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoColor=white)
![Java](https://img.shields.io/badge/Java-21%20LTS-ED8B00?logo=openjdk&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-8.14.9-02303A?logo=gradle&logoColor=white)
![Tests](https://img.shields.io/badge/Tests-178%20passed%20%28126%20unit%20%2B%2052%20E2E%29-2EA44F)

**English** | [Русский](README.ru.md) · [Architecture](docs/ARCHITECTURE.md) · [Progress Log](docs/PROGRESS.md) · [AI-QA Plugin](ai-qa/README.md) · [Live Allure Report](https://sufferhuj.github.io/SettleFlow/)

A **100% clean-room, multi-module Kotlin QA automation framework** for an event-driven merchant acquiring, clearing, reconciliation, and settlement backend (**SettleFlow**). The repository includes both the reusable black-box test framework (`framework/*` + `test-suites`) and a self-contained Dockerized System Under Test (`sut/` + `docker/`), so the entire stack runs reproducibly with zero external dependencies or API keys.

---

## Highlights & Engineering Decisions

- **Strict Black-Box Isolation** — `:sut` is never referenced in any `framework/*` or `:test-suites` dependency graph; tests interact exclusively over REST (`Ktor 3`), Apache Kafka (KRaft), WireMock Admin, and read-only PostgreSQL (`jOOQ`).
- **Two-Level Deterministic Financial Oracle**
  - **Level 1 (`framework:oracle`)**: pure-Kotlin `BigDecimal` oracle with 4 domain sub-oracles (`MatchingOracle`, `FeeAndReserveOracle`, `PayoutAndControlOracle`, `DiscrepancyRecalculationOracle`), composite `SettleFlowOracle` facade, and JSON `OracleCli` (zero LLM calls in tests or CI).
  - **Level 2 (`ai-qa/`)**: clean-room domain knowledge base ([`ai-qa/kb/`](ai-qa/kb/)), reusable agent skill ([`SKILL.md`](ai-qa/skills/settleflow-oracle/SKILL.md)), and 4 JSON scenarios ([`ai-qa/examples/`](ai-qa/examples/)) that delegate money math to `OracleCli` instead of mental arithmetic.
- **Triple Read-Only PostgreSQL Guardrail** — `settleflow_ro` role (`default_transaction_read_only = on`, `SELECT`-only grants) + HikariCP/pgjdbc `readOnly` & `withRollbackGuard` + `PostgresSqlLexer`-backed `ReadOnlySqlGuard` blocking mutating keywords, stacked queries, `SELECT INTO`, locking clauses, and side-effecting admin/sequence functions.
- **Coroutine-Safe Allure & Secret Redaction** — `CoroutineStepElement` (`ThreadContextElement`) bridges `AllureLifecycle.threadContext` across Ktor CIO suspensions, dispatcher hops, and parallel `async` children; `SecretRedactor` recursively masks credentials in headers, URLs, query parameters, and JSON payloads while preserving numeric precision.
- **Hardened HTTP Transport** — one shared Ktor CIO `HttpClient` per host (`SettleFlowApiBase`), streaming `executePrepared` enforcement of `maxResponseBytes` (`16 MiB` default), retries strictly limited to idempotent `GET`/`HEAD`/`OPTIONS` on `502`/`503`/`504`, and live OpenAPI `3.0.3` validation via `OpenApiContractValidator`.
- **Offline, Relocatable jOOQ Codegen** — generates 32 immutable Kotlin files across 9 tables directly from [`V1__init_schema.sql`](sut/src/main/resources/db/migration/V1__init_schema.sql) using `DDLDatabase` and `PathSensitivity.RELATIVE` (zero live DB needed during `verifyUnit`).
- **Deterministic Faults & Concurrency** — scoped `matchesJsonPath` WireMock fault stubs (`502`/`503`/timeout) verifying PostgreSQL ACID rollback and recovery; `CompletableDeferred` barrier races including 10-way `POST /cases`, Kafka duplicate storm with sentinel watermark, and 8-way same/distinct `Idempotency-Key` `approve` races.
- **Strict Quality Gate** — Kotlin K2 `allWarningsAsErrors = true`, `detekt 2.0.0-alpha.8` (`warningsAsErrors: true`), `ktlint-gradle 14.2.0`, `STABLE_CONFIGURATION_CACHE`, and `TYPESAFE_PROJECT_ACCESSORS`.

---

## Verified Test Matrix (178 / 178 Passing)

Last verified full run on `main` (`b1d2d36`, live CI run [`52787762876`](https://github.com/SufferHuj/SettleFlow/actions/runs/52787762876)): **178 tests across 29 suites** — `0` failures, `0` errors, `0` skipped, **0 leftover rows** across all 9 PostgreSQL tables, **0 leftover WireMock stubs** (only the baseline `default-create-case.json` mapping remains), and **0 secret leaks** in `build/allure-results/`.

| Group | Module / Layer | Suites | Tests | Key Coverage |
|---|---|---:|---:|---|
| Unit | `framework:core` | 6 | 20 | `SecretRedactor`, `EnvConfig`, `JsonMapper`, `ApiResponse`, `CoroutineStepElement`, `KtorClientFactory` (retries + streaming cap) |
| Unit | `framework:models` | 1 | 4 | DTO & `BigDecimal` JSON serialization |
| Unit | `framework:database` | 2 | 52 | `ReadOnlySqlGuard` / `PostgresSqlLexer` attack vectors, `ReadOnlyDatabase` rollback guard |
| Unit | `framework:oracle` | 2 | 24 | 4 sub-oracles, `SettleFlowOracle`, `OracleCli` (BOM stripping, strict JSON, relative paths, piped `stdin`) |
| Unit | `framework:clients` | 3 | 13 | `SettleFlowApiBase`, domain clients, `WireMockAdminClient`, `OpenApiContractValidator` |
| Unit | `framework:messaging` | 2 | 7 | Kafka producer configuration & `AsyncAwait` diagnostics |
| Unit | `framework:testdata` | 2 | 6 | `FixtureScope` `NonCancellable` cleanup & `SettlementDataFactory` |
| **Unit subtotal** | **7 framework modules** | **18** | **126** | **Runs 100% offline (no Docker required)** |
| E2E | `smoke` | 1 | 6 | `/healthz`, `/openapi.yaml`, Kafka & WireMock readiness, `settleflow_ro` role identity & `SQLSTATE 25006`/`42501` checks |
| E2E | `api` | 3 | 18 | OpenAPI `3.0.3` contracts (incl. headers & `403`/`409`), merchant CRUD & pagination/filters, RBAC, 4-eyes, `Idempotency-Key` |
| E2E | `kafka` | 3 | 8 | Out-of-order `BatchClosed`, `GATE_FAILED` → recovery, 5 match classes (`0.01` USD / `1` JPY + JSONB), dedup, `updatedAt` upsert, `SETTLED` immutability |
| E2E | `settlement` | 2 | 12 | Oracle parity (`USD`/`EUR`/`JPY`, `HALF_EVEN`, rolling reserve, threshold boundaries), `OPEN` case exclusion, Kafka resolution, `payoutDecision` flips, XLSX (POI) & CSV |
| E2E | `faults` | 1 | 4 | WireMock happy path (`external_case_id` in DB), `502`/`503`/timeout → rollback (`0` cases & `0` audit rows) → recovery |
| E2E | `concurrency` | 1 | 4 | `CompletableDeferred` barriers: 10× `POST /cases`, 10× Kafka duplicate storm, 8× distinct-key & 8× same-key `POST /approve` |
| **E2E subtotal** | **`test-suites` (6 layers)** | **11** | **52** | **Black-box against Docker Compose stand** |
| **Total** | **All modules** | **29** | **178** | **0 fail / 0 error / 0 skip** |

---

## Tech Stack

| Area | Technology & Version |
|---|---|
| Language & JVM | Kotlin `2.5.0` (K2, `-Werror`), JVM `21 LTS` (auto-provisioned via Foojay `1.0.0`) |
| Build & Quality | Gradle `8.14.9`, `build-logic` convention plugins, Detekt `2.0.0-alpha.8`, `ktlint-gradle` `14.2.0` |
| Coroutines & HTTP | `kotlinx-coroutines` `1.11.0`, Ktor `3.6.3` (CIO client / Netty SUT), Jackson `2.23.1` |
| Contracts & Docs | OpenAPI `3.0.3`, Atlassian `swagger-request-validator-core` `2.46.1`, Apache POI `5.5.1` |
| Database | PostgreSQL `16` (`postgres:16-alpine`), Flyway `13.15.0`, jOOQ `3.21.10` (`DDLDatabase`), HikariCP `7.1.0`, pgjdbc `42.7.15` |
| Messaging & Mocks | Apache Kafka `4.1.0` KRaft (Docker) / `kafka-clients` `4.4.0`, WireMock `3.13.2` (Docker) / `wiremock-standalone` `3.13.3` |
| Testing & Reporting | JUnit `5.14.5`, Kotest `6.3.0`, Allure `2.35.6` (`allure-jupiter`) / CLI `2.36.0` (CI), Awaitility `4.4.1`, Datafaker `2.7.0`, Logback `1.6.10` |

See [`gradle/libs.versions.toml`](gradle/libs.versions.toml) and [`docker/docker-compose.yml`](docker/docker-compose.yml) for the complete version definitions.

---

## Repository Layout

```text
qa-kotlin-settleflow/
├── .github/workflows/ci.yml        # 4-stage CI: quality-gate -> e2e-suite -> build-allure-report -> deploy-allure-pages
├── ai-qa/                          # Level 2 oracle: domain KB, SKILL.md, 4 JSON example scenarios
├── build-logic/                    # Convention plugins (kotlin-base, quality, test-suite) + AllureResultsArgumentProvider
├── config/detekt/detekt.yml        # Strict Detekt ruleset (warningsAsErrors: true)
├── docker/                         # docker-compose.yml, multi-stage Dockerfile.sut, PG RO role init, baseline WireMock stub
├── docs/                           # ARCHITECTURE.md and PROGRESS.md
├── framework/
│   ├── core/                       # EnvConfig, KtorClientFactory, SecretRedactor, CoroutineStepElement, ApiResponse, JsonMapper
│   ├── models/                     # Typed REST & Kafka DTOs, enums, BigDecimal serialization
│   ├── oracle/                     # Level 1 oracle: 4 sub-oracles, SettleFlowOracle facade, OracleCli
│   ├── clients/                    # SettleFlowApiBase (1 HttpClient/host), domain clients, WireMockAdminClient, OpenAPI validator
│   ├── database/                   # jOOQ DDLDatabase codegen (9 tables / 32 files), ReadOnlyDatabase, ReadOnlySqlGuard, queries
│   ├── messaging/                  # SettleFlowKafkaProducer + deterministic AsyncAwait helpers
│   └── testdata/                   # FixtureScope (NonCancellable cleanup) + SettlementDataFactory (Datafaker)
├── scripts/                        # sut.sh, sut.ps1, ci-summary.py, scan-allure-secrets.sh
├── sut/                            # Isolated Ktor 3 + PostgreSQL + Kafka service (V1__init_schema.sql, openapi.yaml)
└── test-suites/                    # 6 E2E layers (smoke, api, kafka, settlement, faults, concurrency) + Allure metadata + Kotest assertions
```

---

## Quick Start

### Prerequisites

- **Docker Desktop / Docker Engine** with Compose v2 (only required for E2E tests; unit tests and `OracleCli` run without Docker).
- **JDK 21 LTS** is auto-provisioned via Gradle Foojay Daemon JVM ([`gradle/gradle-daemon-jvm.properties`](gradle/gradle-daemon-jvm.properties)), even if your local `JAVA_HOME` points to another JDK version (e.g., JDK 20). Note: the first run requires internet access to download the JDK toolchain and Maven Central dependencies.

### Default Stand Ports

PostgreSQL binds to host port **`5434`** by default (to avoid colliding with a local `:5432` server). Copy [`.env.example`](.env.example) to `.env` (never commit `.env`) to override `POSTGRES_PORT` for Docker Compose as well as QA client endpoints, credentials, and timeouts (`8080`, `8089`, and `9092` host bindings are fixed in [`docker-compose.yml`](docker/docker-compose.yml)).

| Service | Host Port | Purpose |
|---|---:|---|
| `settleflow-service` | `8080` | REST API, `/healthz`, `/openapi.yaml` |
| `settleflow-wiremock` | `8089` | External Case-Tracker stub & `/__admin` API |
| `settleflow-postgres` | `5434` | PostgreSQL 16 (app role + `settleflow_ro` SELECT-only role) |
| `settleflow-kafka` | `9092` | Single-node Kafka KRaft broker (3 auto-created topics) |

### 1. Run Quality Gate + Unit Tests (No Docker)

Linux / macOS:

```bash
./gradlew verifyUnit --no-daemon
```

Windows PowerShell:

```powershell
.\gradlew.bat verifyUnit --no-daemon
```

### 2. Run the Standalone Financial Oracle CLI (No Docker)

Linux / macOS (file or piped `stdin`):

```bash
./gradlew :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
cat ai-qa/examples/jpy-rounding.json | ./gradlew :framework:oracle:run --quiet --args="-"
```

Windows PowerShell (file or piped `stdin`):

```powershell
.\gradlew.bat :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
Get-Content -Raw ai-qa/examples/jpy-rounding.json | .\gradlew.bat :framework:oracle:run --quiet --args="-"
```

### 3. Start the Docker Stand & Run E2E Tests

Linux / macOS:

```bash
./scripts/sut.sh up
./gradlew cleanAllure :test-suites:test --no-daemon
# Optional tag filter:
./gradlew :test-suites:test -PincludeTags=smoke,api --no-daemon
./scripts/sut.sh down
```

Windows PowerShell:

```powershell
.\scripts\sut.ps1 up
.\gradlew.bat cleanAllure :test-suites:test --no-daemon
# Optional tag filter:
.\gradlew.bat :test-suites:test "-PincludeTags=smoke,api" --no-daemon
.\scripts\sut.ps1 down
```

> **Windows PowerShell tip:** Use `;` instead of `&&` on PowerShell 5.1, and quote both `--args="..."` and comma-separated Gradle properties such as `"-PincludeTags=smoke,api"` (otherwise PowerShell parses `,` as an array operator) so Gradle forwards them cleanly under `STABLE_CONFIGURATION_CACHE`. If `sut.ps1` is blocked by execution policy, invoke it with `powershell -ExecutionPolicy Bypass -File .\scripts\sut.ps1 up`.

---

## CI/CD Pipeline

[`.github/workflows/ci.yml`](.github/workflows/ci.yml) defines a 4-stage pipeline:

1. **`quality-gate`** — runs `./gradlew verifyUnit --no-daemon` (Detekt, ktlint, `-Werror`, 126 unit tests) and smoke-checks `OracleCli` on `ai-qa/examples/mixed-batch-usd.json` (no Docker needed).
2. **`e2e-suite`** — boots the Docker Compose stand (`./scripts/sut.sh up`), executes `:test-suites:test` (with optional `workflow_dispatch` `includeTags`), verifies clean DB/WireMock state, scans `build/allure-results/` for secret leaks, and publishes a JUnit step summary.
3. **`build-allure-report`** — downloads `allure-results`, pulls prior `history/` from GitHub Pages when available, builds the HTML report with Allure CLI `2.36.0` and environment/executor metadata, and re-scans `allure-report/` for secret leaks.
4. **`deploy-allure-pages`** — deploys the report with trend history to [GitHub Pages](https://sufferhuj.github.io/SettleFlow/) on `push` to `main` or `workflow_dispatch`.

---

## Clean-Room Notice

All domain rules, financial formulas, PostgreSQL DDL, OpenAPI `3.0.3` contracts, Kafka schemas, Detekt configuration, and test suites were written from scratch using public acquiring/settlement conventions and open-source Maven Central dependencies. No proprietary code, tariffs, or internal schemas are included.
