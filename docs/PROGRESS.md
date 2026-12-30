# SettleFlow Development Progress Log

[README (EN)](../README.md) | [README (RU)](../README.ru.md) · [Architecture](ARCHITECTURE.md) · [AI-QA Plugin](../ai-qa/README.md)

Chronological engineering log of milestones, completed commits, audit fixes, architectural decisions, and verified metrics for **SettleFlow**.

---

## Stage Summary

| Stage | Commit(s) | Scope | Status |
|---|---|---|---|
| Stage 0 | `e30ca2d` | Gradle multi-module scaffold, `build-logic` convention plugins, Detekt + ktlint quality gate | Completed |
| Stage 1 | `01545d1` | Clean-room Ktor 3 SUT, Flyway `V1__init_schema.sql` (9 tables), OpenAPI `3.0.3`, Docker Compose stand | Completed |
| Stage 2 | `8878f52`, `720d099` | Core SDK, two-level `BigDecimal` oracle + `ai-qa/`, clients, jOOQ RO DB, Kafka, fixtures + audit fixes | Completed |
| Stage 3 | `079e640`, `81a8d2d` | 6 E2E suites, Allure metadata, Kotest assertions + audit fixes (`approveBatch` race fix) | Completed |
| Stage 4 | `b1d2d36` | `.github/workflows/ci.yml` (4-stage CI + Allure Pages), CI scripts & documentation (`README*`, `docs/*`) | Completed |

---

## Milestone Details

### Stage 0 — Scaffold & Quality Gate (`e30ca2d`)
- 29 files created (`+1,096` lines).
- Configured Gradle `8.14.9` wrapper, `settings.gradle.kts` (`STABLE_CONFIGURATION_CACHE`, `TYPESAFE_PROJECT_ACCESSORS`, Foojay `1.0.0` JDK `21 LTS` auto-provisioning via `gradle/gradle-daemon-jvm.properties`), and unified `gradle/libs.versions.toml`.
- Added `build-logic` convention plugins (`settleflow.kotlin-base`, `settleflow.quality`, `settleflow.test-suite`, `AllureResultsArgumentProvider`) and clean-room `config/detekt/detekt.yml` (`warningsAsErrors: true`).
- Enforced Kotlin K2 `allWarningsAsErrors = true`, `-Xjsr305=strict`, and `-jvm-default=no-compatibility`.

### Stage 1 — Autonomous Dockerized SUT (`01545d1`)
- 32 files changed, 4551 insertions(+), 1 deletion(-).
- Implemented isolated `:sut` service (Ktor `3.6.3` Netty, PostgreSQL JDBC, Kafka consumer with manual `commitSync()`, WireMock case-tracker client, Apache POI `5.5.1` XLSX + CSV export service).
- Authored [`V1__init_schema.sql`](../sut/src/main/resources/db/migration/V1__init_schema.sql) (9 tables with constraints and indexes) and OpenAPI `3.0.3` contract ([`openapi.yaml`](../sut/src/main/resources/openapi/openapi.yaml)).
- Built multi-stage non-root [`Dockerfile.sut`](../docker/Dockerfile.sut), [`docker-compose.yml`](../docker/docker-compose.yml) (`postgres:16-alpine` on host port `:5434`, `apache/kafka:4.1.0` KRaft on `:9092`, `wiremock/wiremock:3.13.2` on `:8089`, `settleflow-service` on `:8080`), [`01-init-readonly-role.sh`](../docker/postgres-init/01-init-readonly-role.sh), and cross-platform scripts [`sut.sh`](../scripts/sut.sh) / [`sut.ps1`](../scripts/sut.ps1).

### Stage 2 — Framework SDK, Two-Level Oracle & Audit (`8878f52`, `720d099`)
- Initial implementation (`8878f52`): 40 files (`+2,784` lines); audit remediation (`720d099`): 63 files (`+5,737 / -795` lines).
- **`framework:core`** (6 suites / 20 unit tests): `EnvConfig` (`.env` loader with redacted `toString`), `KtorClientFactory` (idempotent-only retries on `502`/`503`/`504`, streaming `executePrepared` with `16 MiB` response cap), `SecretRedactor` (headers, URL creds, tokens, recursive JSON), `CoroutineStepElement` (`ThreadContextElement` bridging `AllureLifecycle.threadContext`).
- **`framework:models`** (1 suite / 4 unit tests): typed REST/Kafka DTOs and `BigDecimal` serialization.
- **`framework:oracle`** (2 suites / 24 unit tests): `MatchingOracle`, `DiscrepancyRecalculationOracle`, `FeeAndReserveOracle`, `PayoutAndControlOracle`, composite `SettleFlowOracle`, and `OracleCli` (BOM stripping, `FAIL_ON_UNKNOWN_PROPERTIES`, `WRITE_BIGDECIMAL_AS_PLAIN`, relative paths, piped `stdin`).
- **`ai-qa/`**: clean-room KB (`01-domain-and-lifecycle.md`, `02-formulas-and-rounding.md`, `03-api-and-kafka-contracts.md`), `skills/settleflow-oracle/SKILL.md`, and 4 verified JSON scenarios (`mixed-batch-usd.json`, `jpy-rounding.json`, `dispute-recalc.json`, `open-case-and-debit.json`).
- **`framework:clients`** (3 suites / 13 unit tests): `SettleFlowApiBase` (1 shared CIO `HttpClient` per host), domain clients, `WireMockAdminClient`, and `OpenApiContractValidator`.
- **`framework:database`** (2 suites / 52 unit tests): offline relocatable jOOQ `DDLDatabase` codegen (9 tables / 32 Kotlin files), `ReadOnlyDatabase` (`isReadOnly = true`, `isAutoCommit = false`, `statement_timeout = 15s`, `withRollbackGuard`), `PostgresSqlLexer` + `ReadOnlySqlGuard`.
- **`framework:messaging`** (2 suites / 7 unit tests): `SettleFlowKafkaProducer` and deterministic `AsyncAwait` helpers.
- **`framework:testdata`** (2 suites / 6 unit tests): `FixtureScope` (`NonCancellable` cleanup, Allure parameter recording) and `SettlementDataFactory` (Datafaker `2.7.0`).
- **Key Stage 2 audit fixes**: switched `KtorClientFactory` to streaming `executePrepared`, added `PostgresSqlLexer` to harden `ReadOnlySqlGuard` against lexical evasion, hardened `SecretRedactor` compound key/token handling, tightened `OracleCli` strict JSON/BOM/stdin handling, aligned OpenAPI `3.0.3` and repository contracts, and expanded unit coverage to **126 tests**.

### Stage 3 — E2E Suites, Audit & `approveBatch` Race Fix (`079e640`, `81a8d2d`)
- Initial suites (`079e640`): 26 files (`+4,214 / -1` lines, 41 tests); audit remediation (`81a8d2d`): 19 files (`+1,855 / -250` lines, expanded to 52 E2E tests).
- **Key Stage 3 audit findings resolved**:
  - **SUT concurrency bug found and fixed**: in `WorkflowService.approveBatch`, `IdempotencyRepository.find` ran *before* `loadBatchAndMerchant(..., forUpdate = true)`, so 8 concurrent same-key retries could race into `1×200 + 7×409`. Moving `loadBatchAndMerchant(..., forUpdate = true)` before the idempotency lookup fixed it; added an 8-way same-`Idempotency-Key` barrier test verifying `8×200` replays and `1` audit transition.
  - **Kafka duplicate storm watermark**: added a sentinel clearing event on an isolated merchant (plus partition equality check) so deduplication asserts only after duplicates are consumed.
  - **Cross-topic fixture synchronization**: waited for `LedgerPosting` consumption before publishing `BatchClosed` in the high-value dual-control fixture to eliminate flaky `reconcileBatch` races.
  - **Fault rollback & recovery depth**: verified `GET /batches/{id}/cases` (`emptyList()`), `batch_audit_log` (`0` / `1` `CASE_OPENED` rows), and `discrepancy_case.external_case_id` / `external_case_url` via jOOQ; raised timeout stub delay to avoid boundary flake against default timeout.
  - **Settlement & dispute depth**: added full `OPEN`-case exclusion parity checks, Kafka-driven ledger resolution, dynamic `payoutDecision` flips, and exact currency/OOXML MIME/scale checks for CSV and XLSX exports.
  - **OpenAPI & CRUD coverage**: expanded `OpenApiContractTest` to cover `items`, `resolve`, `approve` (`200`/`403`/`409` + headers), and `settle`; added real pagination slicing, item filters, tariff assertions, and `current_user == settleflow_ro` privilege verification in smoke tests.
  - **Failure diagnostic hygiene**: eliminated unsafe `.first()` / `.single()` / unchecked `columns[i]` inside `assertSoftly` so assertion failures report `FAILED` rather than `BROKEN`.
  - **Scale alignment fix**: fixed `KafkaImmutabilityTest` comparison between PostgreSQL `NUMERIC(18,6)` (scale `6`) and API `USD` decimal strings (scale `2`) using `checkScale = false` while preserving exact numeric checks.

### Stage 3 Verified Run Metrics (at `81a8d2d`)
- **Total**: **178 / 178 tests passed** (29 suites, `0` failures, `0` errors, `0` skipped)
  - Unit (`verifyUnit`): **18 suites / 126 tests** (`core` 20, `models` 4, `database` 52, `oracle` 24, `clients` 13, `messaging` 7, `testdata` 6)
  - E2E (`:test-suites:test`): **11 suites / 52 tests** (`smoke` 6, `api` 18, `kafka` 8, `settlement` 12, `faults` 4, `concurrency` 4)
- **PostgreSQL cleanup**: `0` rows remaining across all 9 tables (`acquirer_event`, `batch_audit_log`, `discrepancy_case`, `export_job`, `idempotency_record`, `ledger_posting`, `merchant`, `reconciliation_item`, `settlement_batch`).
- **WireMock cleanup**: `1` baseline mapping (`default-create-case.json`), `0` leftover fault stubs.
- **Allure secret-leak scan**: `0` hits across `build/allure-results/`.

### Stage 4 — CI/CD Pipeline, Allure Pages & Documentation (`b1d2d36`)
- Added 4-stage GitHub Actions workflow [`.github/workflows/ci.yml`](../.github/workflows/ci.yml): `quality-gate` → `e2e-suite` → `build-allure-report` → `deploy-allure-pages`, pinned to **Allure CLI `2.36.0`** (with prior `history/` preservation and environment/executor metadata).
- Added helper scripts [`scripts/ci-summary.py`](../scripts/ci-summary.py) (JUnit step summary publisher) and [`scripts/scan-allure-secrets.sh`](../scripts/scan-allure-secrets.sh) (secret-leak scanner for `build/allure-results/` and `allure-report/`).
- Authored bilingual project documentation (`README.md`, `README.ru.md`), [`docs/ARCHITECTURE.md`](ARCHITECTURE.md), and this progress log.
- **Live CI & Pages verification (at `b1d2d36`)**:
  - GitHub Actions run [`52787762876`](https://github.com/SufferHuj/SettleFlow/actions/runs/52787762876): all 4 jobs **`success`** (`quality-gate`, `e2e-suite`, `build-allure-report`, `deploy-allure-pages`).
  - Live CI badge (`ci.yml/badge.svg`): HTTP 200 (`passing`).
  - Live Allure Pages ([`https://sufferhuj.github.io/SettleFlow/`](https://sufferhuj.github.io/SettleFlow/)): HTTP 200, **`52/52 passed`**, `history/` populated.
- **Post-audit hardening pass**: remediated Stage 4 audit findings across CI workflow/scripts and documentation (Windows PowerShell 5.1 `-PincludeTags` quoting, stale commit/metrics references, `scripts/` layout listing, `.env` port-configurability clarification, `Allure CLI 2.36.0` version parity, EN/RU phrasing alignment, encoded badge URL parentheses, `PostgresSqlLexer.kt` link, Stage 1 diff stat, and piped `stdin` Oracle CLI example for Linux/macOS).

---

## Key Architectural Decisions

| Decision | Rationale |
|---|---|
| Default PostgreSQL host port `5434` | Prevents collision with local developer PostgreSQL instances on `:5432` while keeping internal container port `:5432`. |
| Gradle Foojay Daemon JVM (`21 LTS`) | Ensures consistent Java 21 builds locally and in CI even when a host machine defaults to JDK 20 or another version. |
| jOOQ `DDLDatabase` with `PathSensitivity.RELATIVE` | Keeps codegen 100% offline (no Docker needed for `verifyUnit`) and Gradle build cache relocatable across OS/directories. |
| OpenAPI `3.0.3` (instead of `3.1`) | Matches `swagger-request-validator-core` `2.46.1` cleanly for reliable request/response schema validation. |
| Two-level Oracle (`framework:oracle` + `ai-qa/`) | Keeps tests and CI 100% deterministic with zero LLM calls while enabling AI assistants to compute exact expectations via `OracleCli`. |
| `ThreadContextElement` for Allure steps | Preserves nested step hierarchy across Ktor CIO suspensions and parallel `async` coroutines where `ThreadLocal` loses context. |
| `Kafka` `4.1.0` KRaft single-node broker | Eliminates ZooKeeper overhead and speeds up Docker Compose startup for local and GitHub Actions runs. |
| `warningsAsErrors` in Kotlin, Detekt, and ktlint | Catches regressions and style drift early before E2E runs execute. |
