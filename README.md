# UPI-Inspired Payment Switch

A **UPI-inspired Payment Switch powered by PSPs and banks' CBSs** — an interface-first, synchronous P2P payment switch prototype built with **Java 25**, **Spring Boot 4.2.0** (Spring Framework `7.1.0`), and shared `@HttpExchange` SPI contracts (`switch-contracts`).

> **Scope note:** Transport security, authentication, IP whitelisting, mTLS, payload signing, and MPIN encryption are intentionally omitted from application code and assumed to live at the infrastructure layer. See [ARCHITECTURE.md](ARCHITECTURE.md) and each service's OpenAPI/Swagger UI.

---

## Services & Ports

Each directory is a **standalone Maven project** (no root parent/aggregator `pom.xml`).

| Project | Profile | Port | Role | OpenAPI / UI |
|---|---|---|---|---|
| `switch-contracts` | — | Library JAR | Shared `@HttpExchange` interfaces (`SwitchApi`, `PspApi`, `CbsApi`), DTOs, enums, `PaymentStatusMapper` | Published to `~/.m2` |
| `switch-core` | default | `8080` | Central P2P payment switch, H2 persistence, separate PSP/CBS registries, inline & scheduled CBS status-check reconciliation (`ReqChkTxn`), reversal retry scheduler, transaction & participant dashboard | http://localhost:8080/ · http://localhost:8080/swagger-ui.html |
| `mock-psp` | `psp-alpha` | `8081` | Remitter PSP mock (`@alpha`) | http://localhost:8081/swagger-ui.html |
| `mock-psp` | `psp-beta` | `8082` | Payee PSP mock (`@beta`) | http://localhost:8082/swagger-ui.html |
| `mock-cbs` | `cbs-hdfc` | `9081` | Remitter CBS mock (`HDFC`, incl. `/v1/cbs/status`) + `/mock/accounts/{acct}` | http://localhost:9081/swagger-ui.html |
| `mock-cbs` | `cbs-icic` | `9082` | Payee CBS mock (`ICIC`, incl. `/v1/cbs/status`) + `/mock/accounts/{acct}` | http://localhost:9082/swagger-ui.html |

---

## Prerequisites

- **Java 25** (`jdk-25.0.2`)
- **Apache Maven 3.9+**

---

## Build

Install `switch-contracts` to your local Maven repository first, then build the three standalone services:

```powershell
mvn -f switch-contracts/pom.xml clean install
mvn -f switch-core/pom.xml clean package
mvn -f mock-psp/pom.xml clean package
mvn -f mock-cbs/pom.xml clean package
```

---

## Run All 5 Services Locally

Start each service in its own terminal (at least 2 PSPs and 2 CBS instances are needed for cross-bank P2P flows):

```powershell
java -jar switch-core/target/switch-core-0.1.0-SNAPSHOT.jar
java -jar mock-psp/target/mock-psp-0.1.0-SNAPSHOT.jar --spring.profiles.active=psp-alpha
java -jar mock-psp/target/mock-psp-0.1.0-SNAPSHOT.jar --spring.profiles.active=psp-beta
java -jar mock-cbs/target/mock-cbs-0.1.0-SNAPSHOT.jar --spring.profiles.active=cbs-hdfc
java -jar mock-cbs/target/mock-cbs-0.1.0-SNAPSHOT.jar --spring.profiles.active=cbs-icic
```

---

## Sample Payment & Inspection

### Happy Path (`alice@alpha` → `bob@beta`, ₹100.00)

```powershell
$body = @{
  txnId = "TXN-DEMO-001"
  payer = @{
    vpa = "alice@alpha"
    accountNumber = "1000000001"
    ifsc = "HDFC0001234"
    name = "Alice Sharma"
  }
  payeeVpa = "bob@beta"
  amountPaise = 10000
  currency = "INR"
  note = "Demo transfer"
  timestamp = (Get-Date).ToUniversalTime().ToString("o")
} | ConvertTo-Json -Depth 5

Invoke-RestMethod -Uri "http://localhost:8080/v1/payments/pay" -Method Post -ContentType "application/json" -Body $body
```

### Check Status & Inspect Dashboard

```powershell
# Partner status API
Invoke-RestMethod "http://localhost:8080/v1/payments/TXN-DEMO-001"

# Mock CBS balances
Invoke-RestMethod "http://localhost:9081/mock/accounts/1000000001"
Invoke-RestMethod "http://localhost:9082/mock/accounts/2000000001"
```

Open the embedded Transaction Inspector at http://localhost:8080/ (or deep-link directly to http://localhost:8080/?txnId=TXN-DEMO-001). The dashboard also displays partnered PSP handles and CBS banks via `GET /api/dashboard/participants`.

---

## Seeded Mock Test Data & Fault Triggers

| Scenario | Payer Account / VPA | Payee VPA | Expected Result |
|---|---|---|---|
| Happy path | `alice@alpha` (`1000000001`, HDFC, ₹10,000) | `bob@beta` (`2000000001`, ICIC, ₹5,000) | `200 COMPLETED` (`00`) |
| Insufficient funds | `alice-low@alpha` (`1000000002`, HDFC, ₹5) | `bob@beta` | `200 DEBIT_FAILED` (`U51`) |
| Post-resolve self-transfer | `alice@alpha` (`1000000001`) | `alice-alias@alpha` (`1000000001`) | `422 REJECTED` (`U13`) |
| Payee VPA not found | `alice@alpha` | `nobody@beta` | `422 VPA_FAILED` (`U28`) |
| Payee VPA inactive | `alice@alpha` | `inactive@beta` | `422 VPA_FAILED` (`U29`) |
| Unregistered payee bank | `alice@alpha` | `unregistered@beta` (`SBIN0001111`) | `422 ROUTING_FAILED` (`U17`) |
| Credit decline + auto-reversal | `alice@alpha` | `frozen@beta` (`2000000999`, frozen) | `200 REVERSED` (`U31`) |
| Reversal failure (retry scheduled) | `1000000998` (HDFC, `failReversal: true`) | `revfail@beta` (`2000000999`, frozen) | `202 REVERSAL_FAILED` (`U96`) |
| Ambiguous credit timeout | `alice@alpha` | `slow@beta` (`2000000888`, 6.5s delay) | `202 CREDIT_UNKNOWN` (`U90`, inline status check sees `PENDING`, reconciled in background; no reversal) |
| Ambiguous debit timeout | `1000000888` (HDFC, 6.5s delay) | `bob@beta` | `202 DEBIT_UNKNOWN` (`U90`, inline status check sees `PENDING`, reconciled in background) |

---

## Automated End-to-End Smoke Test

Run against freshly spawned services (uses in-memory H2 for `switch-core` so `./data/switchdb` is untouched):

```powershell
powershell -ExecutionPolicy Bypass -File scripts/smoke-test.ps1
```

Or run against already-running services on ports `8080`, `8081`, `8082`, `9081`, `9082`:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/smoke-test.ps1 -UseRunning
```

---

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — system topology, package graph, state machine, failure classification, status-check reconciliation, and invariants
- [scripts/smoke-test.ps1](scripts/smoke-test.ps1) — automated end-to-end smoke test covering happy path, idempotent replay, insufficient funds (`U51`), credit decline + auto-reversal (`U31`), payee VPA not found (`U28`), and status lookup
