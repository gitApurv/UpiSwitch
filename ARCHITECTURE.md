# UPI-Inspired Payment Switch Architecture

This document describes the architecture of **UpiSwitch**, a **UPI-inspired Payment Switch powered by PSPs and banks' CBSs**: four standalone Maven projects built with **Java 25**, **Spring Boot 4.2.0** (Spring Framework `7.1.0`), and an **interface-first SPI** (`switch-contracts`).

> **Scope note:** Transport security, authentication, IP whitelisting, mTLS, payload signing, and MPIN encryption are handled at the **infrastructure layer** and intentionally omitted from application code.

---

## 1. System Topology

```mermaid
flowchart LR
    RPSP["Remitter PSP (e.g. psp-alpha :8081)"]
    UI["Embedded Inspector UI (:8080/)"]
    SW["switch-core (:8080)"]
    PPSP["Payee PSP (e.g. psp-beta :8082)"]
    RCBS["Remitter CBS (e.g. cbs-hdfc :9081)"]
    PCBS["Payee CBS (e.g. cbs-icic :9082)"]
    DB[("H2 Database (./data/switchdb)")]

    RPSP -->|"POST /v1/payments/pay<br/>GET /v1/payments/{txnId}"| SW
    UI -->|"GET /api/dashboard/**"| SW
    SW -->|"POST /v1/psp/vpa/resolve"| PPSP
    SW -->|"POST /v1/cbs/debit<br/>POST /v1/cbs/reversal<br/>POST /v1/cbs/status"| RCBS
    SW -->|"POST /v1/cbs/credit<br/>POST /v1/cbs/status"| PCBS
    SW --- DB
```

| Project | Role | Default Port(s) | Key Endpoints |
|---|---|---|---|
| `switch-contracts` | Thin published SPI library (`@HttpExchange` interfaces, DTO records, enums, `PaymentStatusMapper`) | n/a (JAR) | n/a |
| `switch-core` | Central synchronous P2P payment switch, H2 persistence, separate PSP/CBS registries, inline & scheduled CBS status-check reconciliation, reversal retry scheduler, transaction & participant dashboard | `8080` | `/v1/payments/pay`, `/v1/payments/{txnId}`, `/api/dashboard/**`, `/` |
| `mock-psp` | Two-profile mock PSP implementing `PspApi` (`psp-alpha`, `psp-beta`) | `8081`, `8082` | `/v1/psp/vpa/resolve` |
| `mock-cbs` | Two-profile mock CBS implementing `CbsApi` (`cbs-hdfc`, `cbs-icic`) + fault triggers | `9081`, `9082` | `/v1/cbs/debit`, `/v1/cbs/credit`, `/v1/cbs/reversal`, `/v1/cbs/status`, `/mock/accounts/{acct}` |

---

## 2. Standalone Project Dependency Model

There is **no root parent/aggregator `pom.xml`**. Each directory is an independent Maven project mirroring real-world ownership across the switch operator, PSPs, and CBS banks.

```mermaid
flowchart BT
    SC["com.upiswitch:switch-contracts:0.1.0-SNAPSHOT<br/>(spring-web, jakarta.validation-api, jackson-annotations)"]
    CORE["switch-core<br/>(spring-boot-starter-parent:4.2.0)"]
    PSP["mock-psp<br/>(spring-boot-starter-parent:4.2.0)"]
    CBS["mock-cbs<br/>(spring-boot-starter-parent:4.2.0)"]

    CORE -->|"implements SwitchApi<br/>proxies PspApi, CbsApi"| SC
    PSP -->|"implements PspApi"| SC
    CBS -->|"implements CbsApi"| SC
```

- `switch-contracts` imports `spring-boot-dependencies:4.2.0` BOM only (no Spring Boot server/JPA starters, no `spring-boot-maven-plugin`) and publishes to `~/.m2/repository` via `mvn clean install`.
- Service projects inherit `spring-boot-starter-parent:4.2.0` directly, use parent-managed **Lombok** (excluded from executable JARs), and auto-serve live OpenAPI 3.1 docs via `springdoc-openapi-starter-webmvc-ui:3.2.0` at `/v3/api-docs` and `/swagger-ui.html`.

### Contract Subpackages (`switch-contracts`)

- `com.upiswitch.contracts.api` — `SwitchApi`, `PspApi`, `CbsApi` (`@HttpExchange` interfaces used on both server controllers and `HttpServiceProxyFactory` clients)
- `com.upiswitch.contracts.dto.payment` — `PayerDetails`, `PaymentRequest`, `PaymentResponse`
- `com.upiswitch.contracts.dto.psp` — `VpaResolveRequest`, `VpaResolveResponse`
- `com.upiswitch.contracts.dto.cbs` — `CbsDebitRequest`, `CbsCreditRequest`, `CbsReversalRequest`, `CbsTxnResponse`, `CbsTxnStatusRequest`, `CbsTxnStatusResponse`
- `com.upiswitch.contracts.dto.common` — `ErrorResponse`
- `com.upiswitch.contracts.enums` — `PaymentStatus`, `DetailedState`, `ReversalStatus`, `VpaStatus`, `CbsTxnStatus`, `CbsTxnOperation`, `CbsTxnQueryStatus`, `ParticipantStatus`, `HopType`, `HopOutcome`, `ResponseCode`
- `com.upiswitch.contracts.support` — `PaymentStatusMapper` (single mapping from `DetailedState` → `PaymentStatus`, HTTP status `200`/`202`/`422` via `HttpStatus.UNPROCESSABLE_CONTENT`, and `isInFlight`)

---

## 3. `switch-core` Internal Architecture

Packages form a clean acyclic dependency graph:

```mermaid
flowchart TD
    WEB["payment.web<br/>(SwitchController)"]
    DASH["dashboard<br/>(DashboardController,<br/>DashboardService, DTOs)"]
    CWEB["common.web<br/>(GlobalExceptionHandler)"]
    SVC["payment.service<br/>(PaymentOrchestrator,<br/>PaymentTransactionService,<br/>OrchestrationResult)"]
    SCHED["payment.scheduler<br/>(ReversalRetryScheduler/Service,<br/>StatusCheckReconciliationScheduler/Service)"]
    SUP["payment.support<br/>(PaymentIdentifiers, RrnGenerator)"]
    EXC["payment.exception<br/>(Invalid / Conflict / NotFound)"]
    GW["gateway<br/>(DownstreamExecutor, DownstreamResult)"]
    REGP["registry.psp<br/>(PspRegistry, YamlPspRegistry, PspEntry)"]
    REGC["registry.cbs<br/>(CbsRegistry, YamlCbsRegistry, CbsEntry)"]
    HTTP["registry.http<br/>(HttpClientFactory)"]
    REPO["payment.repository<br/>(Transaction & HopLog repos)"]
    MOD["payment.model<br/>(PaymentTransaction, PaymentHopLog)"]
    CFG["config<br/>(Routing, ReversalRetry, StatusCheck, Scheduling, OpenApi)"]

    WEB --> SVC
    DASH --> REPO
    DASH --> EXC
    DASH --> REGP
    DASH --> REGC
    CWEB --> EXC
    SCHED --> SVC
    SCHED --> GW
    SCHED --> REGC
    SCHED --> REPO
    SCHED --> CFG
    SVC --> GW
    SVC --> REGP
    SVC --> REGC
    SVC --> REPO
    SVC --> SUP
    SVC --> EXC
    SVC --> CFG
    GW --> REGP
    GW --> REGC
    GW --> REPO
    GW --> SUP
    REGP --> HTTP
    REGC --> HTTP
    REGP --> CFG
    REGC --> CFG
    REPO --> MOD
```

### Why Separate `PspRegistry` and `CbsRegistry`
PSPs and CBS banks have distinct routing keys (`@handle` vs 4-char IFSC prefix), distinct APIs (`PspApi` vs `CbsApi`), distinct SLAs (`3s` vs `5s` default read timeout), and independent lifecycles (a single bank can operate as both a PSP and a CBS; suspending its `@handle` must not block its CBS from serving other PSPs).

Both registries are currently YAML-backed (`switch.routing.psps` and `switch.routing.banks`) behind clean interfaces, caching one typed `HttpServiceProxyFactory` + `RestClientAdapter` (JDK `HttpClient`) proxy per normalized key. Swapping to DB-backed registries later requires no changes to orchestration or gateway code.

### Embedded Dashboard (`dashboard` + `static/`)
- `GET /api/dashboard/transactions?status=&q=&limit=` — global KPI summary counts and newest-first transaction list (limit clamped to `1..200`; SQL `LIKE` wildcards escaped).
- `GET /api/dashboard/transactions/{txnId}` — full transaction snapshot including reversal/status-check metadata and ordered `payment_hop_logs`.
- `GET /api/dashboard/participants` — lists all configured PSP handles and CBS bank participants from `PspRegistry.findAll()` and `CbsRegistry.findAll()` (including suspended entries).
- Static assets under `src/main/resources/static/` (`index.html`, `styles.css`, `app.js`) serve the Transaction Inspector UI at `/`.

---

## 4. End-to-End Payment Sequence

```mermaid
sequenceDiagram
    participant RPSP as Remitter PSP
    participant SW as switch-core
    participant DB as H2 Database
    participant PPSP as Payee PSP
    participant RCBS as Remitter CBS
    participant PCBS as Payee CBS

    RPSP->>SW: POST /v1/payments/pay (txnId, payer, payeeVpa, amountPaise)
    SW->>SW: Upfront same-VPA check (U13 → 400 ErrorResponse)
    SW->>DB: Idempotency check / INSERT INITIATED (saveAndFlush in REQUIRES_NEW)
    SW->>SW: Lookup PspRegistry(@handle) & CbsRegistry(payer IFSC prefix)
    SW->>PPSP: POST /v1/psp/vpa/resolve
    PPSP-->>SW: 200 ACTIVE (accountNumber, ifsc, holderName)
    SW->>DB: Save resolved payee (validate ACTIVE fields & payee bank, post-resolve U13)

    SW->>DB: Flush DEBIT_PENDING (pre-call lease)
    SW->>RCBS: POST /v1/cbs/debit
    alt Debit times out / 5xx / empty or malformed 200
        SW->>DB: Flush DEBIT_UNKNOWN (statusCheckStartedAt, attempts=1, lease)
        SW->>RCBS: POST /v1/cbs/status (inline DEBIT status check)
        alt Confirmed SUCCESS
            SW->>DB: Flush DEBITED (proceed to credit)
        else Confirmed FAILED
            SW->>DB: Flush DEBIT_FAILED
            SW-->>RPSP: 200 PaymentResponse (FAILED, DEBIT_FAILED)
        else PENDING / NOT_FOUND / unresolved
            SW->>DB: Keep DEBIT_UNKNOWN (U90, next_status_check_at set)
            SW-->>RPSP: 202 PaymentResponse (PENDING, U90)
        end
    else Debit succeeds
        RCBS-->>SW: 200 SUCCESS (debitCbsRefId)
        SW->>DB: Flush DEBITED
    else Debit explicitly fails / 4xx / connect failure
        SW->>DB: Flush DEBIT_FAILED (U51/U30/U92)
        SW-->>RPSP: 200 PaymentResponse (FAILED, DEBIT_FAILED)
    end

    SW->>DB: Flush CREDIT_PENDING (pre-call lease)
    SW->>PCBS: POST /v1/cbs/credit
    alt Credit succeeds
        PCBS-->>SW: 200 SUCCESS (creditCbsRefId)
        SW->>DB: Flush COMPLETED (00)
        SW-->>RPSP: 200 PaymentResponse (COMPLETED)
    else Credit explicitly fails / 4xx / connect failure
        PCBS-->>SW: 200 FAILED (U31) / 4xx / connect error
        SW->>DB: Flush CREDIT_FAILED (short transition lease) → REVERSAL_PENDING (attempts=1, pre-call lease)
        SW->>RCBS: POST /v1/cbs/reversal (originalDebitCbsRefId)
        alt Reversal succeeds
            RCBS-->>SW: 200 SUCCESS (reversalCbsRefId)
            SW->>DB: Flush REVERSED (code=U31)
            SW-->>RPSP: 200 PaymentResponse (FAILED, REVERSED)
        else Reversal explicitly fails / 4xx / connect failure
            SW->>DB: Flush REVERSAL_FAILED (U96, next_reversal_retry_at set)
            SW-->>RPSP: 202 PaymentResponse (PENDING, U96)
        else Reversal times out / 5xx / empty or malformed 200
            SW->>DB: Flush REVERSAL_UNKNOWN (reversalStatusCheckStartedAt, U96, pre-call lease)
            SW->>RCBS: POST /v1/cbs/status (inline REVERSAL status check)
            alt Confirmed SUCCESS
                SW->>DB: Flush REVERSED (code=U31)
                SW-->>RPSP: 200 PaymentResponse (FAILED, REVERSED)
            else Confirmed FAILED
                SW->>DB: Flush REVERSAL_FAILED (U96, next_reversal_retry_at set)
                SW-->>RPSP: 202 PaymentResponse (PENDING, U96)
            else PENDING / NOT_FOUND / unresolved
                SW->>DB: Keep REVERSAL_UNKNOWN (U96, next_reversal_retry_at set)
                SW-->>RPSP: 202 PaymentResponse (PENDING, U96)
            end
        end
    else Credit times out / 5xx / empty or malformed 200
        SW->>DB: Flush CREDIT_UNKNOWN (statusCheckStartedAt, attempts=1, lease)
        SW->>PCBS: POST /v1/cbs/status (inline CREDIT status check)
        alt Confirmed SUCCESS
            SW->>DB: Flush COMPLETED (00)
            SW-->>RPSP: 200 PaymentResponse (COMPLETED)
        else Confirmed FAILED
            SW->>DB: Flush CREDIT_FAILED → REVERSAL_PENDING (inline auto-reversal)
            SW->>RCBS: POST /v1/cbs/reversal
        else PENDING / NOT_FOUND / unresolved
            SW->>DB: Keep CREDIT_UNKNOWN (U90, next_status_check_at set) — NO auto-reversal
            SW-->>RPSP: 202 PaymentResponse (PENDING, U90)
        end
    end
```

---

## 5. Transaction State Machine

```mermaid
stateDiagram-v2
    [*] --> INITIATED
    INITIATED --> ROUTING_FAILED: Unknown/suspended handle (U16) or bank (U17)
    INITIATED --> VPA_FAILED: NOT_FOUND (U28), INACTIVE (U29), PSP error/bad payload (U91)
    INITIATED --> REJECTED: Post-resolve self-transfer (U13)
    INITIATED --> DEBIT_PENDING: Flush before CBS debit (with pre-call lease)

    DEBIT_PENDING --> DEBITED: Debit 200 SUCCESS
    DEBIT_PENDING --> DEBIT_FAILED: Debit FAILED / 4xx / connect fail
    DEBIT_PENDING --> DEBIT_UNKNOWN: Debit ambiguous (U90), or expired pre-call lease watchdog

    DEBIT_UNKNOWN --> DEBITED: Inline/bg status check SUCCESS
    DEBIT_UNKNOWN --> DEBIT_FAILED: Inline/bg status check FAILED / graced NOT_FOUND
    DEBIT_UNKNOWN --> DEBIT_UNKNOWN: Status check unresolved (U90, retry)

    DEBITED --> CREDIT_PENDING: Flush before CBS credit (with pre-call lease)
    DEBITED --> REVERSAL_PENDING: Bg status check confirmed post-timeout debit (U90 auto-reverse), or expired lease watchdog

    CREDIT_PENDING --> COMPLETED: Credit 200 SUCCESS (00)
    CREDIT_PENDING --> CREDIT_FAILED: Credit FAILED / 4xx / connect fail (with short lease)
    CREDIT_PENDING --> CREDIT_UNKNOWN: Credit ambiguous (U90), or expired pre-call lease watchdog

    CREDIT_UNKNOWN --> COMPLETED: Inline/bg status check SUCCESS (00)
    CREDIT_UNKNOWN --> CREDIT_FAILED: Inline/bg status check FAILED / graced NOT_FOUND (with short lease)
    CREDIT_UNKNOWN --> CREDIT_UNKNOWN: Status check unresolved (U90, retry)

    CREDIT_FAILED --> REVERSAL_PENDING: Flush before inline auto-reversal, bg handoff, or expired lease watchdog

    REVERSAL_PENDING --> REVERSED: Reversal 200 SUCCESS
    REVERSAL_PENDING --> REVERSAL_FAILED: Reversal FAILED / 4xx / connect fail (U96)
    REVERSAL_PENDING --> REVERSAL_UNKNOWN: Reversal ambiguous (U96), or expired lease with attempts > 0

    REVERSAL_UNKNOWN --> REVERSED: Inline/bg status check SUCCESS (restores original code)
    REVERSAL_UNKNOWN --> REVERSAL_FAILED: Inline/bg status check FAILED / graced NOT_FOUND (U96)
    REVERSAL_UNKNOWN --> REVERSAL_UNKNOWN: Status check unresolved or CBS unavailable (U96, retry)

    REVERSAL_FAILED --> REVERSAL_PENDING: Retry sweep
    REVERSAL_FAILED --> REVERSAL_PENDING: Retry sweep (flush before reverse)

    COMPLETED --> [*]
    ROUTING_FAILED --> [*]
    VPA_FAILED --> [*]
    REJECTED --> [*]
    DEBIT_FAILED --> [*]
    REVERSED --> [*]
```

| HTTP Status | Body | States |
|---|---|---|
| `200 OK` | `PaymentResponse` | `COMPLETED`, `DEBIT_FAILED`, `REVERSED` |
| `202 Accepted` | `PaymentResponse` | `INITIATED`, `DEBIT_PENDING`, `DEBIT_UNKNOWN`, `DEBITED`, `CREDIT_PENDING`, `CREDIT_UNKNOWN`, `CREDIT_FAILED`, `REVERSAL_PENDING`, `REVERSAL_UNKNOWN`, `REVERSAL_FAILED` |
| `422 Unprocessable Content` | `PaymentResponse` | `ROUTING_FAILED`, `VPA_FAILED`, `REJECTED` |
| `400 Bad Request` | `ErrorResponse` | Bean validation errors, malformed JSON, type mismatches, upfront same-VPA (`U13`) |
| `404 Not Found` | `ErrorResponse` | `GET /v1/payments/{txnId}` or dashboard detail miss (`U04`) |
| `409 Conflict` | `ErrorResponse` | Same `txnId` with mismatched core fields (`U19`) |

---

## 6. Downstream Failure Classification (`DownstreamExecutor`)

All outbound PSP and CBS calls pass through `com.upiswitch.core.gateway.DownstreamExecutor`, exposing five domain methods (`resolveVpa`, `debit`, `credit`, `reverse`, `checkTxnStatus`). `resolveVpa` delegates to `executePsp`, `debit`/`credit`/`reverse` delegate to `executeCbs` (validating via `validateCbsBody`), and `checkTxnStatus` delegates to `executeCbsStatus` (validating via `validateCbsStatusBody`). Every call writes one truncated `payment_hop_logs` row inside `finally`.

| Downstream Result | HTTP / Network Condition | Debit Effect | Credit Effect | Reversal Effect | Status Check Effect |
|---|---|---|---|---|---|
| `Ok(body)` | HTTP `200` with valid non-null JSON (`cbsRefId` required when `status == SUCCESS`) | `DEBITED` or `DEBIT_FAILED` | `COMPLETED` or `CREDIT_FAILED` → reverse | `REVERSED` or `REVERSAL_FAILED` | `SUCCESS`/`FAILED`/graced `NOT_FOUND` resolve; else keep `*_UNKNOWN` (`U90`/`U96`) |
| `ClientError(4xx)` | HTTP `4xx` (rejected before posting) | `DEBIT_FAILED` (`U30`) | `CREDIT_FAILED` → reverse (`U31`) | `REVERSAL_FAILED` (`U96`, retry) | Keep `*_UNKNOWN` (`U90`/`U96`, schedule next check) |
| `ConnectFailure` | `HttpConnectTimeoutException`, `ConnectException`, `UnknownHostException`, `UnresolvedAddressException` (bytes never sent) | `DEBIT_FAILED` (`U92`) | `CREDIT_FAILED` → reverse (`U92`) | `REVERSAL_FAILED` (`U96`, retry) | Keep `*_UNKNOWN` (`U90`/`U96`, schedule next check) |
| `Ambiguous` | HTTP `5xx`, read `HttpTimeoutException` / `SocketTimeoutException`, I/O or unexpected runtime error, empty/null `200`, or malformed `200` (missing `status` or missing `cbsRefId` on `SUCCESS`) | Flush `DEBIT_UNKNOWN` + inline `POST /v1/cbs/status`; if unresolved, stay `DEBIT_UNKNOWN` (`U90`) for bg reconciliation | Flush `CREDIT_UNKNOWN` + inline `POST /v1/cbs/status`; if unresolved, stay `CREDIT_UNKNOWN` (`U90`, **no** reversal) for bg reconciliation | Flush `REVERSAL_UNKNOWN` + inline `POST /v1/cbs/status (REVERSAL)`; if unresolved, stay `REVERSAL_UNKNOWN` (`U96`) and confirm status before retrying | Keep `*_UNKNOWN` (`U90`/`U96`, schedule next check) |

- For `CBS_STATUS_CHECK` hop logs, `SUCCESS` and `PENDING` map to `HopOutcome.SUCCESS`; `FAILED` and `NOT_FOUND` map to `HopOutcome.FAILED`.
- `HttpConnectTimeoutException` extends `HttpTimeoutException`, so `isConnectFailure` always runs before `isReadTimeout`.

---

## 7. Reliability, Concurrency & Idempotency Invariants

- **Flush-before-hop:** `PaymentTransactionService.saveState` commits each state transition in its own `REQUIRES_NEW` transaction *before* calling the next remote system, so mid-flight crashes leave inspectable `*_PENDING` rows (and `DEBITED` / `CREDIT_FAILED` carry a short transition lease `preCallLeaseBufferMs` for watchdog recovery). Before flushing, `truncateDownstreamFields` truncates variable-length downstream strings to column limits.
- **Duplicate INSERT race handling:** Initial `INITIATED` insertion runs in `REQUIRES_NEW` via `repository.saveAndFlush(txn)`. On concurrent duplicate `txnId` inserts, `PaymentOrchestrator.processPay` catches `DataIntegrityViolationException`, re-reads the winning committed row, and replays or throws `IdempotencyConflictException` (`U19`).
- **Normalized idempotency matching:** `matchesCoreFields` compares trimmed `payer.accountNumber` (exact case), trimmed/uppercased `payer.ifsc`, trimmed/lowercased `payeeVpa`, exact `amountPaise`, and trimmed/uppercased `currency`. Replays preserve canonical HTTP status and set `X-Idempotent-Replay: true` (including in-flight duplicates, which return `202`).
- **Optimistic locking:** `@Version Long version` (`@Setter(AccessLevel.NONE)`) on `payment_transactions` prevents silent concurrent overwrites.
- **Exact integer money:** `amountPaise` (`BIGINT` / `long`, min `1`), `"INR"` only — no floating-point math anywhere.
- **Pre-call leases on retries & status checks:** Before calling a remote CBS in `executeAutoReversal`, `ReversalRetryService`, inline status checks (`PaymentOrchestrator`), or `StatusCheckReconciliationService`, the next-attempt timestamp is pushed forward by `backoffDelayMs(attempt) + connectTimeoutMs + readTimeoutMs` so concurrent sweeps do not double-call a slow in-flight CBS. Retries/polls never clear `next_*_at` at `maxAttempts`; they log `ERROR` and continue indefinitely at capped exponential backoff.
- **Reversal retry safety boundary:** `ReversalRetryScheduler` / `ReversalRetryService` retry **only** `REVERSAL_PENDING`, `REVERSAL_UNKNOWN`, and `REVERSAL_FAILED`. For `REVERSAL_UNKNOWN` or `REVERSAL_PENDING` with `reversal_attempts > 0` (ambiguous previous attempt or post-attempt crash), `ReversalRetryService` promotes/keeps `REVERSAL_UNKNOWN` (recording `reversal_status_check_started_at` on entry) and runs `POST /v1/cbs/status (REVERSAL)` **first** — marking `REVERSED` directly on `SUCCESS` without re-POSTing `reverse`, keeping `REVERSAL_UNKNOWN (U96)` on `PENDING`/unresolved or if the payer CBS is temporarily unavailable (never downgrading to `REVERSAL_FAILED`), and only re-POSTing `reverse` (via `REVERSAL_PENDING`) on confirmed `FAILED` or graced `NOT_FOUND` (measured from `reversal_status_check_started_at`; returns `false` if `null`). For `REVERSAL_FAILED` or fresh handoffs (`reversal_attempts = 0`), it flushes `REVERSAL_PENDING` and calls `POST /v1/cbs/reversal` directly. Defaults under `switch.reversal-retry.*`: `enabled: true`, `interval-ms: 30000`, `initial-delay-ms: 30000`, `max-attempts: 5`, exponential backoff `initialDelayMs * 2^(attempts-1)` capped at `2^5`. On retry/status success, `response_code` restores the original code extracted from `reversal_reason` (e.g., `U31` or `U90`). Past `max-attempts`, it logs `ERROR` for ops visibility and continues capped-backoff retries indefinitely. Ambiguous `DEBIT_*` / `CREDIT_*` rows are **never** touched by `ReversalRetryScheduler`.
- **Status-check / reconciliation (`ReqChkTxn`):** On any `DownstreamResult.Ambiguous` debit or credit, `PaymentOrchestrator` immediately runs an inline `POST /v1/cbs/status` (`statusCheckAttempts = 1`, with pre-call lease). Unresolved rows are polled by `StatusCheckReconciliationScheduler` / `StatusCheckReconciliationService` (defaults under `switch.status-check.*`: `enabled: true`, `interval-ms: 30000`, `initial-delay-ms: 30000`, `max-attempts: 5`, `not-found-grace-ms: 30000`, `not-found-min-attempts: 2`, `pre-call-lease-buffer-ms: 10000`, same capped exponential backoff). `NOT_FOUND` only resolves once both `statusCheckAttempts >= notFoundMinAttempts` and age since `status_check_started_at` (falling back to `createdAt` only if `null`) `>= notFoundGraceMs`. In the background:
  - `CREDIT_UNKNOWN`: `SUCCESS` → `COMPLETED (00)`; `FAILED` / graced `NOT_FOUND` → `CREDIT_FAILED` (with short lease) → `REVERSAL_PENDING` → `ReversalRetryService.retryTransaction(txn)`. Expired `CREDIT_PENDING` rows (past `connectTimeoutMs + readTimeoutMs + preCallLeaseBufferMs`) are promoted to `CREDIT_UNKNOWN` first, and expired `CREDIT_FAILED` rows (past `preCallLeaseBufferMs`) are automatically handed off to reversal preserving their original code.
  - `DEBIT_UNKNOWN`: `SUCCESS` → flush `DEBITED` (with short lease) → `REVERSAL_PENDING` → `ReversalRetryService.retryTransaction(txn)` (`REVERSED / U90`); `FAILED` / graced `NOT_FOUND` → `DEBIT_FAILED`. Expired `DEBIT_PENDING` rows (past `connectTimeoutMs + readTimeoutMs + preCallLeaseBufferMs`, default buffer `10000ms`) are promoted to `DEBIT_UNKNOWN` first so live in-flight debits are never raced, and expired `DEBITED` rows (past `preCallLeaseBufferMs` before `CREDIT_PENDING`/`REVERSAL_PENDING` is flushed) are automatically handed off to reversal (`U90`).
  - Both `DEBIT_UNKNOWN` and `CREDIT_UNKNOWN` keep polling indefinitely at capped exponential backoff (logging `ERROR` once `status_check_attempts >= max_attempts` for ops visibility). `NOT_FOUND` grace is always measured from `status_check_started_at` (set on entry into `*_UNKNOWN`).

---

## 8. Persistence Schema (`switch-core`)

### `payment_transactions`
- **PK:** `txn_id VARCHAR(64)` | **Unique:** `rrn VARCHAR(12)`
- **Parties:** `payer_vpa VARCHAR(321)`, `payer_account_number VARCHAR(64)`, `payer_ifsc VARCHAR(11)`, `payer_name VARCHAR(128)`, `payee_vpa VARCHAR(321)`, `payee_account_number VARCHAR(64)`, `payee_ifsc VARCHAR(11)`, `payee_name VARCHAR(128)`
- **Amount & Metadata:** `amount_paise BIGINT`, `currency VARCHAR(3)`, `note VARCHAR(100)`
- **State:** `status VARCHAR(16)`, `detailed_state VARCHAR(32)`, `response_code VARCHAR(8)`, `response_message VARCHAR(255)`
- **CBS Refs:** `debit_cbs_ref_id VARCHAR(64)`, `credit_cbs_ref_id VARCHAR(64)`, `reversal_cbs_ref_id VARCHAR(64)`
- **Reversal & Retry:** `reversal_status VARCHAR(16)`, `reversal_reason VARCHAR(255)`, `reversal_attempts INT`, `reversal_status_check_started_at TIMESTAMP`, `next_reversal_retry_at TIMESTAMP` (index `idx_payment_txn_reversal_retry` on `(detailed_state, next_reversal_retry_at)`)
- **Status-Check Reconciliation:** `status_check_attempts INT DEFAULT 0`, `status_check_started_at TIMESTAMP`, `next_status_check_at TIMESTAMP` (index `idx_payment_txn_status_check` on `(detailed_state, next_status_check_at)`)
- **Audit:** `created_at TIMESTAMP`, `updated_at TIMESTAMP`, `version BIGINT`

### `payment_hop_logs`
- **PK:** `id BIGINT IDENTITY` | **Index:** `idx_payment_hop_logs_txn_id` on `txn_id`
- **Fields:** `txn_id VARCHAR(64)`, `hop VARCHAR(32)`, `target_participant VARCHAR(64)`, `target_url VARCHAR(512)`, `http_status INT` (nullable), `outcome VARCHAR(16)`, `response_code VARCHAR(8)` (nullable), `latency_ms BIGINT`, `created_at TIMESTAMP`

---

## 9. Planned Evolution (Out of Scope for v1)

- **DB-backed `PspRegistry` and `CbsRegistry`** with runtime onboarding/suspend APIs (zero orchestration change required).
- **Multi-instance scheduler locking** (e.g., ShedLock / `FOR UPDATE SKIP LOCKED`) when running more than one `switch-core` replica.
- **PostgreSQL** replacing H2 via datasource configuration only.
- **Collect, QR/merchant, mandates, balance enquiry, settlement/reconciliation files.**
