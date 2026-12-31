# SettleFlow

[![CI](https://github.com/SufferHuj/SettleFlow/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/SufferHuj/SettleFlow/actions/workflows/ci.yml)
[![Allure Report](https://img.shields.io/badge/Allure-Report-FF6C37)](https://sufferhuj.github.io/SettleFlow/)
[![Kotlin](https://img.shields.io/badge/Kotlin-JDK%2021-7F52FF?logo=kotlin&logoColor=white)](gradle/libs.versions.toml)

**English** · [Русский](#ru)

SettleFlow is a Kotlin test automation framework for payment reconciliation and merchant payouts. It includes a Ktor service that matches clearing events from an acquirer with internal ledger entries and calculates how much to pay each merchant.

The tests send events through Kafka and compare REST responses, PostgreSQL records and exported reports against an independent calculation model. The model uses `BigDecimal` and runs without the service.

## Test suites

| Suite | What it checks |
| --- | --- |
| [Unit](framework/) | HTTP clients, fixtures, SQL safeguards and settlement calculations |
| [Smoke](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/smoke/) | Service readiness, Kafka, WireMock and read-only database access |
| [API](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/api/) | Merchant configuration, batch operations, permissions and OpenAPI contracts |
| [Kafka](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/kafka/) | Out-of-order events, duplicates and reconciliation of clearing and ledger records |
| [Settlement](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/settlement/) | Fees, reserves, currency rounding, disputes, payouts and CSV/XLSX exports |
| [Concurrency](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/concurrency/) | Conflicting updates and repeated approvals |
| [Faults](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/faults/) | Rollback and recovery when the external case tracker fails or times out |

## Project structure

The [calculation model](framework/oracle/) and the [service](sut/) are separate modules. The integration suite maps test data to the model's inputs and reads the service database through a dedicated read-only role.

```text
framework/
  core/        Configuration, Ktor transport, redaction and Allure steps
  models/      REST and Kafka contracts
  clients/     SettleFlow and WireMock clients, OpenAPI validation
  database/    Read-only PostgreSQL queries with jOOQ
  messaging/   Kafka producer and coroutine polling
  oracle/      Independent calculations and command-line runner
  testdata/    Data factories and per-test cleanup
test-suites/   End-to-end tests and shared assertions
sut/           Ktor service and database migrations
docker/        PostgreSQL, Kafka, WireMock and the service
scripts/       Environment management, CI summaries and report checks
```

[Architecture guide](docs/ARCHITECTURE.md) · [Example scenarios](ai-qa/examples/) · [AI-QA tools](ai-qa/README.md)

## Quick start

Use JDK 21 and the included Gradle Wrapper. From the repository root, run the static checks and unit tests, then calculate the expected payout for a sample batch. Neither command needs Docker.

```sh
./gradlew verifyUnit
./gradlew :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
```

## Running tests

Start Docker with Compose v2. The stack uses localhost ports `8080` (API), `8089` (WireMock), `9092` (Kafka) and `5434` (PostgreSQL). To override defaults, copy [.env.example](.env.example) to `.env`. Environment variables take precedence.

```sh
./scripts/sut.sh up
./gradlew cleanAllure :test-suites:test
./scripts/sut.sh down
```

For a subset, add `"-PincludeTags=smoke,api"` to the test command. **The `down` script deletes the stack's volumes.** Use a disposable test environment.

<details>
<summary>Windows PowerShell</summary>

```powershell
.\gradlew.bat verifyUnit
.\gradlew.bat :framework:oracle:run --quiet "--args=ai-qa/examples/mixed-batch-usd.json"
.\scripts\sut.ps1 up
.\gradlew.bat cleanAllure :test-suites:test
.\scripts\sut.ps1 down
```

</details>

## CI and reports

[GitHub Actions](.github/workflows/ci.yml) runs ktlint, Detekt, unit tests, the calculation CLI and the Docker suite. It checks PostgreSQL and WireMock for leftover test data and scans Allure results and HTML reports for exposed secrets.

Download the `allure-report` artifact from a workflow run or open the [published report for main](https://sufferhuj.github.io/SettleFlow/).

---

<a id="ru"></a>

[English](#settleflow) · **Русский**

SettleFlow — фреймворк на Kotlin для автоматизированного тестирования сверки платежей и расчёта выплат продавцам. В репозиторий входит сервис на Ktor, который сопоставляет данные эквайера с проводками внутреннего учёта и рассчитывает сумму выплаты.

Тесты отправляют события через Kafka и сверяют ответы REST API, записи в PostgreSQL и выгрузки отчётов с независимой расчётной моделью. Модель использует `BigDecimal` и работает без запуска сервиса.

## Что проверяется

| Набор | Проверки |
| --- | --- |
| [Модульные тесты](framework/) | HTTP-клиенты, подготовка данных, ограничения SQL и расчёт выплат |
| [Smoke](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/smoke/) | Готовность сервиса, Kafka, WireMock и доступ к БД только на чтение |
| [API](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/api/) | Настройки продавцов, операции с пакетами платежей, права доступа и контракты OpenAPI |
| [Kafka](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/kafka/) | Нарушение порядка событий, дубликаты и сверка клиринговых данных с проводками |
| [Расчёты](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/settlement/) | Комиссии, резервы, валютное округление, споры, выплаты и выгрузки CSV/XLSX |
| [Конкурентные запросы](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/concurrency/) | Конфликтующие изменения и повторное подтверждение выплат |
| [Сбои](test-suites/src/test/kotlin/io/github/sufferhuj/settleflow/suites/faults/) | Откат транзакций и восстановление при ошибках и таймаутах внешней системы обработки обращений |

## Структура проекта

[Расчётная модель](framework/oracle/) и [сервис](sut/) находятся в отдельных модулях. Интеграционные тесты преобразуют данные в формат модели и проверяют состояние БД через отдельную роль с доступом только на чтение.

```text
framework/
  core/        Конфигурация, HTTP на Ktor, маскирование данных и шаги Allure
  models/      Модели REST и Kafka
  clients/     Клиенты SettleFlow и WireMock, проверка OpenAPI
  database/    Запросы к PostgreSQL через jOOQ только на чтение
  messaging/   Отправка событий в Kafka и ожидание результата в корутинах
  oracle/      Независимые расчёты и запуск из командной строки
  testdata/    Фабрики данных и очистка после каждого теста
test-suites/   Сквозные тесты и общие проверки
sut/           Сервис на Ktor и миграции БД
docker/        PostgreSQL, Kafka, WireMock и сервис
scripts/       Управление стендом, сводки CI и проверка отчётов
```

[Архитектура](docs/ARCHITECTURE.md) · [Примеры сценариев](ai-qa/examples/) · [Инструменты AI-QA](ai-qa/README.md)

## Быстрый старт

Понадобится JDK 21. Gradle Wrapper уже есть в репозитории. Из корня проекта запустите статический анализ и модульные тесты, затем рассчитайте ожидаемую выплату для примера пакета платежей. Обе команды работают без Docker.

```sh
./gradlew verifyUnit
./gradlew :framework:oracle:run --quiet --args="ai-qa/examples/mixed-batch-usd.json"
```

## Запуск тестов

Запустите Docker с Compose v2. На локальной машине стенд использует порты `8080` (API), `8089` (WireMock), `9092` (Kafka) и `5434` (PostgreSQL). Для изменения настроек скопируйте [.env.example](.env.example) в `.env`. Переменные окружения имеют приоритет.

```sh
./scripts/sut.sh up
./gradlew cleanAllure :test-suites:test
./scripts/sut.sh down
```

Чтобы запустить только часть тестов, добавьте `"-PincludeTags=smoke,api"` к команде Gradle. **Скрипт `down` удаляет тома стенда.** Используйте отдельное тестовое окружение.

<details>
<summary>Windows PowerShell</summary>

```powershell
.\gradlew.bat verifyUnit
.\gradlew.bat :framework:oracle:run --quiet "--args=ai-qa/examples/mixed-batch-usd.json"
.\scripts\sut.ps1 up
.\gradlew.bat cleanAllure :test-suites:test
.\scripts\sut.ps1 down
```

</details>

## CI и отчёты

[GitHub Actions](.github/workflows/ci.yml) запускает ktlint, Detekt, модульные тесты, расчётную модель и сквозные тесты в Docker. После прогона CI проверяет, остались ли тестовые данные в PostgreSQL и заглушки в WireMock, а также ищет секреты в результатах Allure и HTML-отчёте.

Скачайте артефакт `allure-report` из конкретного запуска или откройте [опубликованный отчёт для main](https://sufferhuj.github.io/SettleFlow/).
