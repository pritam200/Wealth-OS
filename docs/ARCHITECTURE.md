# Architecture Documentation — Indian Markets AI Platform

## 1. Overall Application Architecture

The platform is a **modular monolith** backed by Spring Boot 3.5.3 (Java 25) and a React 19 + TypeScript 6 SPA, deployed behind Caddy 2 and Nginx on an ARM64 VM (or via Docker Compose locally).

```mermaid
flowchart TB
    Browser["Browser (React 19 SPA)"]
    Caddy["Caddy 2 (TLS 80/443)"]
    Nginx["Frontend Container (Nginx)"]
    API["Spring Boot 3.5.3 Backend (48 Domain Modules)"]
    PG[("PostgreSQL 16 / Neon")]
    Redis[("Redis 7 (Provisioned, Unused by Cache)")]
    Ollama["Ollama (Local LLM)"]
    Gemini["Google Gemini API"]
    Gmail["Google Gmail API + Pub/Sub"]
    Market["Yahoo Finance / NSE / AMFI / RSS"]
    Setu["Setu Account Aggregator"]
    SMTP["SMTP Relay / Mailgun Inbound"]

    Browser -->|HTTPS| Caddy
    Caddy --> Nginx
    Nginx -->|Static Assets| Browser
    Nginx -->|/api/* proxy| API
    API -->|JPA / HikariCP| PG
    API -.->|Configured but cache=simple| Redis
    API --> Ollama
    API --> Gemini
    API --> Gmail
    API --> Market
    API --> Setu
    API --> SMTP
```

---

## 2. Frontend Architecture

- **Entry & Routing (`frontend/src/App.tsx`):** `BrowserRouter` defines 5 top-level routes (`/login`, `/register`, `/admin/login`, `/admin`, `/stock/:symbol`, `/*` → `AppShell`). All 25+ main tabs are rendered inside `AppShell` via React state (`activeTab`, default `1` = Market Trends) rather than URL routes.
- **Code Splitting:** Every major tab and page is loaded with `React.lazy` inside a `Suspense` boundary (`TabSkeleton`) and isolated by `TabErrorBoundary` (keyed by `activeTab`).
- **State Management:** 3 persisted Zustand stores (`authStore`, `themeStore`, `privacyStore`), zero React Contexts, and 2 domain hooks (`useSyncJob`, `useResearch`).
- **API Layer (`frontend/src/api/client.ts` + 41 modules):**
  - Axios instance attaches `Authorization: Bearer <access_token>` from `localStorage`.
  - Implements an in-memory GET deduplication and 20-second response cache for summary/overview endpoints (cleared on non-GET mutations).
  - 401 response interceptor attempts a refresh via `/api/auth/refresh` (note: contains a critical rotation bug — see `docs/BUG_REPORT.md`).

---

## 3. Backend Architecture

- **Modular Monolith (`com.marketai.*`):** 48 domain packages following a standard layered structure (`controller` → `service` → `repository` → `entity` / `dto`).
- **Cross-Cutting Infrastructure (`com.marketai.common`):**
  - `SecurityConfig` + `CorsConfig`
  - `GlobalExceptionHandler` (centralized RFC-style error responses)
  - `SlowRequestLog` (logs `/api/*` requests ≥ 500 ms with SQL statement counts to `logs/slow-requests.log`)
  - `QueryCounter` (Hibernate `StatementInspector` counting SQL queries per HTTP request)
  - `PageCaches` (in-memory page cache executor)
  - Schema: Flyway migrations only (`db/migration/V1..V14`); Hibernate `validate`
  - `JobHealthRecorder` (persists last run status/duration for scheduled jobs in `scheduled_job_health`)
- **Architecture Enforcement:** ArchUnit (`HoldingLedgerInvariantTest`) enforces bytecode-level single-writer invariants on `Holding` quantities.

---

## 4. Authentication & Authorization Flow

```mermaid
sequenceDiagram
    participant U as User / Browser
    participant FE as React SPA
    participant F1 as JwtAuthFilter
    participant F2 as AdminAccessFilter
    participant Auth as AuthController / AuthService
    participant DB as PostgreSQL

    U->>FE: Register (email)
    FE->>Auth: POST /api/auth/register/otp/request
    Auth->>DB: Store BCrypt(OTP) in email_otps
    Auth-->>U: Send OTP via SMTP
    U->>FE: Enter OTP
    FE->>Auth: POST /api/auth/register/otp/verify
    Auth-->>FE: Short-lived verificationToken (20m)
    FE->>Auth: POST /api/auth/register (with verificationToken)
    Auth->>DB: Create User (BCrypt-12) + SHA-256(refreshToken)
    Auth-->>FE: accessToken (24h HS256) + refreshToken (7d UUID)

    Note over FE,F2: Subsequent Authenticated Request
    FE->>F1: GET /api/... (Bearer accessToken)
    F1->>F1: Validate JWT -> set SecurityContext
    F1->>F2: If /api/admin/** -> check RateLimit, Lockdown, IP Allowlist, Email Allowlist, X-Confirm-Environment, MFA
    F2-->>FE: 200 OK (or opaque 403 + AdminRequestLog)
```

### Dual Admin Model
1. **Installation Admin (`AdminAccess`):** Gates `/api/llm-config/**`. Allows `ADMIN_EMAILS`, `ROLE_ADMIN`, or the first-created user.
2. **Admin Console (`admin` package):** Gates `/api/admin/**` via `AdminAccessFilter` + `AdminAuthz`. Enforces IP allowlist, email allowlist, per-minute rate limit, emergency lockdown, `X-Confirm-Environment` header in `PRODUCTION`, TOTP MFA step-up (15-min window) for mutating/sensitive operations, and append-only hash-chained audit events.

---

## 5. Data Processing & Ingestion Flow

```mermaid
flowchart LR
    Sources["Gmail / Forwarded Mail / Manual Upload / CAS PDF / Setu AA"]
    Unlock["PdfImportService (PasswordStrategy + Saved Passwords + PAN/DOB)"]
    Parse["Deterministic Parsers + LearnedTemplates + EmailLLMParserService (Gemini/Ollama)"]
    Guard{"Confidence >= 0.85?"}
    Review["ReviewQueue (email_review_items)"]
    Import["ParsedEmailImporter + TransactionFingerprinter"]
    Domain["Domain Tables (holdings, transactions, expenses, incomes, card_statements, ...)"]
    Canonical["Canonical Data Platform (transaction_candidates -> canonical_transactions)"]
    Recon["Reconciliation Center & DataAuditService"]

    Sources --> Unlock --> Parse --> Guard
    Guard -->|No| Review -->|Human Approval| Import
    Guard -->|Yes| Import
    Import --> Domain --> Canonical --> Recon
```

---

## 6. Background Jobs & Asynchronous Processing

Spring `@EnableScheduling` is enabled with a **6-thread scheduler pool** (`spring.task.scheduling.pool.size: 6`). `@EnableAsync` is **not** used; background work uses dedicated `ThreadPoolExecutor` instances or daemon threads.

| Mechanism | Component | Schedule / Trigger | Concurrency & Locking |
|---|---|---|---|
| **Durable Sync Queue** | `SyncJobWorker` + `SyncJobRunner` | Polls every 5s; stale reclaim every 120s | Pool size 2 (`app.sync.worker.concurrency`); DB-backed `SyncLockService` (`sync_locks`, 30s heartbeat, 3m stale takeover) |
| **Gmail Polling & Watch** | `GmailSyncScheduler` | Incremental 30m; retry failed 7d; watch renew 1d | Enqueues `SyncJob` rows; tracked by `JobHealthRecorder` |
| **Market & NAV Refresh** | `HoldingPriceRefreshScheduler`, `AmfiNavService`, `MfNavHistoryScheduler`, `MarketDataService` | Market hours 30m cron; AMFI 21:30; MF history 22:00; sector 18:30 weekdays | Per-user / per-ticker isolation |
| **Ledger & Reconciliation** | `HoldingReconciliationScheduler`, `ReconciliationScheduler`, `DataPlatformScheduler` | Daily fixedDelay; AA sync 05:30; grace sweep 03:15; startup backfill | Per-user / per-connection try/catch |
| **Personal Finance Sweeps** | `DepositMaturityScheduler`, `NetWorthSnapshotScheduler`, `SipScheduleAutoCreator`, `InboundService`, `LlmUsageService` | Daily / nightly crons (23:30, 03:20, 03:30, 06:30) | Per-user isolation |
| **Daily LLM Research** | `ResearchScheduler` | 16:00 IST weekdays (*disabled by default*) | Quota-aware pacing (60s between subjects) |
| **News RSS** | `NewsService` | FixedRate 30m | Per-feed try/catch |

---

## 7. Error Handling & Observability

- **Backend Exceptions:** `GlobalExceptionHandler` maps domain/Spring exceptions cleanly (`400`, `401`, `403`, `404`, `405`, `409`, `503`, `500`) without leaking stack traces to clients.
- **Performance Telemetry:** `SlowRequestLog` + `QueryCounter` log slow endpoints (≥500 ms) with exact SQL query counts and in-flight concurrency.
- **Auditability:** `AdminRequestLog`, hash-chained `AdminAuditEvent`, `AiAuditTrail`, `LlmCallLog`, `LedgerAuditEvent`, and `ScheduledJobHealth`.
- **Health Check:** `/actuator/health` (details hidden) used by Docker healthchecks.
