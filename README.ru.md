# SettleFlow QA Automation Framework

[![CI](https://github.com/SufferHuj/SettleFlow/actions/workflows/ci.yml/badge.svg)](https://github.com/SufferHuj/SettleFlow/actions/workflows/ci.yml)
[![Allure Report](https://img.shields.io/badge/Allure%20Report-GitHub%20Pages-blue?logo=qameta)](https://sufferhuj.github.io/SettleFlow/)
![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoColor=white)
![Java](https://img.shields.io/badge/Java-21%20LTS-ED8B00?logo=openjdk&logoColor=white)
![Gradle](https://img.shields.io/badge/Gradle-8.14.9-02303A?logo=gradle&logoColor=white)
![Tests](https://img.shields.io/badge/Tests-178%20passed%20%28126%20unit%20%2B%2052%20E2E%29-2EA44F)

[English](README.md) | **Русский** · [Архитектура](docs/ARCHITECTURE.md) · [Журнал разработки](docs/PROGRESS.md) · [AI-QA плагин](ai-qa/README.md) · [Allure Report](https://sufferhuj.github.io/SettleFlow/)

**100% clean-room многомодульный фреймворк автотестирования на Kotlin** для событийно-ориентированного бэкенда эквайринга, клиринга, сверки и расчётов с мерчантами (**SettleFlow**). В репозиторий входят как переиспользуемый black-box фреймворк (`framework/*` + `test-suites`), так и автономный Docker-стенд тестируемого сервиса (`sut/` + `docker/`), поэтому вся система запускается воспроизводимо без внешних сервисов и LLM API-ключей.

---

## Ключевые инженерные решения

- **Строгая black-box изоляция** — модуль `:sut` никогда не подключается в зависимости `framework/*` или `:test-suites`. Взаимодействие идёт исключительно через REST (`Ktor 3`), Apache Kafka (KRaft), WireMock Admin и read-only PostgreSQL (`jOOQ`).
- **Двухуровневый детерминированный финансовый оракул**
  - **Уровень 1 (`framework:oracle`)**: pure-Kotlin оракул на `BigDecimal` из 4 суборакулов (`MatchingOracle`, `FeeAndReserveOracle`, `PayoutAndControlOracle`, `DiscrepancyRecalculationOracle`), фасада `SettleFlowOracle` и JSON-утилиты `OracleCli` (ноль вызовов LLM в тестах и CI).
  - **Уровень 2 (`ai-qa/`)**: clean-room база знаний ([`ai-qa/kb/`](ai-qa/kb/)), скилл для AI-агентов ([`SKILL.md`](ai-qa/skills/settleflow-oracle/SKILL.md)) и 4 JSON-сценария ([`ai-qa/examples/`](ai-qa/examples/)), которые считают суммы через `OracleCli`, исключая галлюцинации.
- **Тройная read-only защита PostgreSQL** — роль `settleflow_ro` (`default_transaction_read_only = on`, права только на `SELECT`) + HikariCP/pgjdbc `readOnly` и `withRollbackGuard` + `ReadOnlySqlGuard` на базе лексера `PostgresSqlLexer`, блокирующий мутирующие ключевые слова, мультизапросы (stacked queries), `SELECT INTO`, блокировки и админ-/sequence-функции с побочными эффектами.
- **Coroutine-safe Allure и маскирование секретов** — `CoroutineStepElement` (`ThreadContextElement`) переносит стек `AllureLifecycle.threadContext` через приостановки Ktor CIO, переключения диспетчеров и дочерние `async`-корутины; `SecretRedactor` рекурсивно маскирует секреты в заголовках, URL, параметрах и JSON-телах, сохраняя точность чисел.
- **Защищённый HTTP-транспорт** — один общий Ktor CIO `HttpClient` на хост (`SettleFlowApiBase`), потоковое ограничение `maxResponseBytes` (`16 MiB` по умолчанию) через `executePrepared`, ретраи строго для идемпотентных `GET`/`HEAD`/`OPTIONS` на `502`/`503`/`504` и живая проверка контракта OpenAPI `3.0.3` через `OpenApiContractValidator`.
- **Офлайн- и переносимая кодогенерация jOOQ** — 32 иммутабельных Kotlin-файла для 9 таблиц генерируются напрямую из [`V1__init_schema.sql`](sut/src/main/resources/db/migration/V1__init_schema.sql) через `DDLDatabase` с `PathSensitivity.RELATIVE` (для `verifyUnit` живая БД не нужна).
- **Детерминированные сбои и гонки** — точечные `matchesJsonPath`-заглушки WireMock (`502`/`503`/timeout) с доказательством ACID-отката в PostgreSQL и восстановления; барьерные гонки на `CompletableDeferred` (10× `POST /cases`, шквал из 10 дублей Kafka со sentinel watermark, 8× конкурентных `POST /approve` с разными и одинаковыми `Idempotency-Key`).
- **Жёсткий quality gate** — Kotlin K2 `allWarningsAsErrors = true`, `detekt 2.0.0-alpha.8` (`warningsAsErrors: true`), `ktlint-gradle 14.2.0`, `STABLE_CONFIGURATION_CACHE` и `TYPESAFE_PROJECT_ACCESSORS`.

---

## Верифицированная матрица тестов (178 / 178 зелёные)

Последний подтверждённый полный прогон на `main` (`b1d2d36`, CI-запуск [`52787762876`](https://github.com/SufferHuj/SettleFlow/actions/runs/52787762876)): **178 тестов в 29 сьютах** — `0` падений, `0` ошибок, `0` пропущенных, **0 оставшихся строк** во всех 9 таблицах PostgreSQL, **0 лишних WireMock-заглушек** (только базовая `default-create-case.json`) и **0 утечек секретов** в `build/allure-results/`.

| Группа | Модуль / Слой | Сьюты | Тесты | Ключевое покрытие |
|---|---|---:|---:|---|
| Unit | `framework:core` | 6 | 20 | `SecretRedactor`, `EnvConfig`, `JsonMapper`, `ApiResponse`, `CoroutineStepElement`, `KtorClientFactory` (ретраи и потоковый лимит) |
| Unit | `framework:models` | 1 | 4 | Сериализация DTO и `BigDecimal` |
| Unit | `framework:database` | 2 | 52 | `ReadOnlySqlGuard` / `PostgresSqlLexer` (обходы и атаки), `ReadOnlyDatabase` и rollback guard |
| Unit | `framework:oracle` | 2 | 24 | 4 суборакула, `SettleFlowOracle`, `OracleCli` (удаление BOM, строгий JSON, относительные пути, `stdin`) |
| Unit | `framework:clients` | 3 | 13 | `SettleFlowApiBase`, доменные клиенты, `WireMockAdminClient`, `OpenApiContractValidator` |
| Unit | `framework:messaging` | 2 | 7 | Конфигурация Kafka-продюсера и диагностика `AsyncAwait` |
| Unit | `framework:testdata` | 2 | 6 | Очистка `FixtureScope` (`NonCancellable`) и `SettlementDataFactory` |
| **Итого Unit** | **7 модулей фреймворка** | **18** | **126** | **100% офлайн (без Docker)** |
| E2E | `smoke` | 1 | 6 | `/healthz`, `/openapi.yaml`, готовность Kafka и WireMock, имя роли `settleflow_ro` и проверка `SQLSTATE 25006`/`42501` |
| E2E | `api` | 3 | 18 | Контракты OpenAPI `3.0.3` (включая заголовки и `403`/`409`), CRUD мерчантов, пагинация/фильтры, RBAC, 4-eyes, `Idempotency-Key` |
| E2E | `kafka` | 3 | 8 | Out-of-order `BatchClosed`, `GATE_FAILED` → восстановление, 5 исходов матчинга (`0.01` USD / `1` JPY + JSONB), дедуп, `updatedAt` upsert, неизменяемость `SETTLED` |
| E2E | `settlement` | 2 | 12 | Сверка с оракулом (`USD`/`EUR`/`JPY`, `HALF_EVEN`, rolling reserve, границы порогов), исключение `OPEN`-кейсов, разрешение через Kafka, смена `payoutDecision`, XLSX (POI) и CSV |
| E2E | `faults` | 1 | 4 | Happy path WireMock (`external_case_id` в БД), `502`/`503`/timeout → откат (`0` кейсов и `0` записей аудита) → восстановление |
| E2E | `concurrency` | 1 | 4 | Барьеры `CompletableDeferred`: 10× `POST /cases`, 10× дублей Kafka, 8× `POST /approve` с разными и одинаковыми `Idempotency-Key` |
| **Итого E2E** | **`test-suites` (6 слоёв)** | **11** | **52** | **Black-box против Docker Compose стенда** |
| **Всего** | **Все модули** | **29** | **178** | **0 fail / 0 error / 0 skip** |

---

## Технологический стек

| Категория | Технологии и версии |
|---|---|
| Язык и JVM | Kotlin `2.5.0` (K2, `-Werror`), JVM `21 LTS` (автозагрузка через Foojay `1.0.0`) |
| Сборка и качество | Gradle `8.14.9`, convention plugins в `build-logic`, Detekt `2.0.0-alpha.8`, `ktlint-gradle` `14.2.0` |
| Корутины и HTTP | `kotlinx-coroutines` `1.11.0`, Ktor `3.6.3` (CIO-клиент / Netty SUT), Jackson `2.23.1` |
| Контракты и документы | OpenAPI `3.0.3`, Atlassian `swagger-request-validator-core` `2.46.1`, Apache POI `5.5.1` |
| База данных | PostgreSQL `16` (`postgres:16-alpine`), Flyway `13.15.0`, jOOQ `3.21.10` (`DDLDatabase`), HikariCP `7.1.0`, pgjdbc `42.7.15` |
| Сообщения и моки | Apache Kafka `4.1.0` KRaft (Docker) / `kafka-clients` `4.4.0`, WireMock `3.13.2` (Docker) / `wiremock-standalone` `3.13.3` |
| Тестирование и отчёты | JUnit `5.14.5`, Kotest `6.3.0`, Allure `2.35.6` (`allure-jupiter`) / CLI `2.36.0` (CI), Awaitility `4.4.1`, Datafaker `2.7.0`, Logback `1.6.10` |

Полный список зависимостей и образов — в [`gradle/libs.versions.toml`](gradle/libs.versions.toml) и [`docker/docker-compose.yml`](docker/docker-compose.yml).

---

## Структура репозитория

```text
qa-kotlin-settleflow/
├── .github/workflows/ci.yml        # 4 стадии CI: quality-gate -> e2e-suite -> build-allure-report -> deploy-allure-pages
├── ai-qa/                          # Уровень 2 оракула: база знаний, SKILL.md, 4 JSON-сценария
├── build-logic/                    # Convention plugins (kotlin-base, quality, test-suite) + AllureResultsArgumentProvider
├── config/detekt/detekt.yml        # Строгий конфиг Detekt (warningsAsErrors: true)
├── docker/                         # docker-compose.yml, multi-stage Dockerfile.sut, init-скрипт роли RO, заглушка WireMock
├── docs/                           # ARCHITECTURE.md и PROGRESS.md
├── framework/
│   ├── core/                       # EnvConfig, KtorClientFactory, SecretRedactor, CoroutineStepElement, ApiResponse, JsonMapper
│   ├── models/                     # Типизированные DTO, enum, сериализация BigDecimal
│   ├── oracle/                     # Уровень 1 оракула: 4 суборакула, фасад SettleFlowOracle, OracleCli
│   ├── clients/                    # SettleFlowApiBase (1 HttpClient/хост), доменные клиенты, WireMockAdminClient, OpenAPI-валидатор
│   ├── database/                   # Кодогенерация jOOQ DDLDatabase (9 таблиц / 32 файла), ReadOnlyDatabase, ReadOnlySqlGuard, запросы
│   ├── messaging/                  # SettleFlowKafkaProducer + детерминированные утилиты AsyncAwait
│   └── testdata/                   # FixtureScope (очистка в NonCancellable) + SettlementDataFactory (Datafaker)
├── scripts/                        # sut.sh, sut.ps1, ci-summary.py, scan-allure-secrets.sh (управление стендом и CI)
├── sut/                            # Изолированный сервис Ktor 3 + PostgreSQL + Kafka (V1__init_schema.sql, openapi.yaml)
└── test-suites/                    # 6 E2E-слоёв (smoke, api, kafka, settlement, faults, concurrency) + Allure-разметка и Kotest-ассершены
```

---

## Быстрый старт

### Требования

- **Docker Desktop / Docker Engine** с Compose v2 (нужен только для E2E-тестов; unit-тесты и `OracleCli` запускаются без Docker).
- **JDK 21 LTS** скачивается автоматически через Gradle Foojay Daemon JVM ([`gradle/gradle-daemon-jvm.properties`](gradle/gradle-daemon-jvm.properties)), даже если локально установлена другая версия JDK (например, JDK 20). При первом запуске нужен доступ к сети для загрузки toolchain и зависимостей из Maven Central.

### Порты стенда по умолчанию

PostgreSQL по умолчанию слушает порт **`5434`** на хосте, чтобы не конфликтовать с локальным `:5432`. Скопируйте [`.env.example`](.env.example) в `.env` (не коммитьте `.env`), чтобы переопределить `POSTGRES_PORT` для Docker Compose, а также эндпоинты QA-клиентов, учётные данные и таймауты (хост-порты `8080`, `8089` и `9092` зафиксированы в [`docker-compose.yml`](docker/docker-compose.yml)).

| Сервис | Порт на хосте | Назначение |
|---|---:|---|
| `settleflow-service` | `8080` | REST API, `/healthz`, `/openapi.yaml` |
| `settleflow-wiremock` | `8089` | Внешний стаб Case-Tracker и `/__admin` |
| `settleflow-postgres` | `5434` | PostgreSQL 16 (роль приложения + SELECT-only роль `settleflow_ro`) |
| `settleflow-kafka` | `9092` | Одноузловой брокер Kafka KRaft (3 топика) |

### 1. Quality gate и unit-тесты (без Docker)

Linux / macOS:

```bash
./gradlew verifyUnit --no-daemon
```

Windows PowerShell:

```powershell
.\gradlew.bat verifyUnit --no-daemon
```

### 2. Запуск финансового Oracle CLI (без Docker)

Linux / macOS (файл или `stdin`):

```bash
./gradlew :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
cat ai-qa/examples/jpy-rounding.json | ./gradlew :framework:oracle:run --quiet --args="-"
```

Windows PowerShell (файл или `stdin`):

```powershell
.\gradlew.bat :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
Get-Content -Raw ai-qa/examples/jpy-rounding.json | .\gradlew.bat :framework:oracle:run --quiet --args="-"
```

### 3. Поднятие Docker-стенда и запуск E2E-тестов

Linux / macOS:

```bash
./scripts/sut.sh up
./gradlew cleanAllure :test-suites:test --no-daemon
# Опциональная фильтрация по тегам:
./gradlew :test-suites:test -PincludeTags=smoke,api --no-daemon
./scripts/sut.sh down
```

Windows PowerShell:

```powershell
.\scripts\sut.ps1 up
.\gradlew.bat cleanAllure :test-suites:test --no-daemon
# Опциональная фильтрация по тегам:
.\gradlew.bat :test-suites:test "-PincludeTags=smoke,api" --no-daemon
.\scripts\sut.ps1 down
```

> **Подсказка для Windows PowerShell:** В PowerShell 5.1 используйте `;` вместо `&&` и берите в кавычки как `--args="..."`, так и свойства со списком через запятую вроде `"-PincludeTags=smoke,api"` (иначе PowerShell разбирает `,` как оператор массива), чтобы аргументы корректно передавались в `.\gradlew.bat` при включённом `STABLE_CONFIGURATION_CACHE`. Если политика выполнения блокирует скрипт, запускайте `powershell -ExecutionPolicy Bypass -File .\scripts\sut.ps1 up`.

---

## CI/CD пайплайн

[`.github/workflows/ci.yml`](.github/workflows/ci.yml) состоит из 4 стадий:

1. **`quality-gate`** — `./gradlew verifyUnit --no-daemon` (Detekt, ktlint, `-Werror`, 126 unit-тестов) и smoke-проверка `OracleCli` на `ai-qa/examples/mixed-batch-usd.json` (без Docker).
2. **`e2e-suite`** — поднятие стенда (`./scripts/sut.sh up`), запуск `:test-suites:test` (поддерживается `includeTags` при `workflow_dispatch`), проверка чистоты БД и WireMock, сканирование `build/allure-results/` на утечки секретов и JUnit-сводка в step summary.
3. **`build-allure-report`** — скачивание `allure-results`, загрузка прошлой `history/` с GitHub Pages (при наличии), сборка HTML-отчёта через Allure CLI `2.36.0` с метаданными окружения и executor и повторный скан `allure-report/` на секреты.
4. **`deploy-allure-pages`** — публикация отчёта с историей трендов на [GitHub Pages](https://sufferhuj.github.io/SettleFlow/) при `push` в `main` или ручном `workflow_dispatch`.

---

## Уведомление о clean-room разработке

Предметная область, финансовые формулы, схема PostgreSQL, контракт OpenAPI `3.0.3`, форматы Kafka-событий, конфигурация Detekt и автотесты созданы с нуля на основе общепринятых стандартов эквайринга и открытых библиотек Maven Central. Проект не содержит проприетарного кода, тарифов или внутренних схем.
