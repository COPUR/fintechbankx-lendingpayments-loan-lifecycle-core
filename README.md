# fintechbankx-lendingpayments-loan-lifecycle-core

Core Banking Loan Lifecycle and E-Money Wallet Ledger service (`svc-ln-loan-lifecycle`) for the FinTechBankX `LEND` domain family, delivering DDD/Hexagonal domain authority, contract-first OpenAPI 3.1 / AsyncAPI 3.0 interfaces, FAPI 2.0 interaction/idempotency controls, and transactional CloudEvents outbox publishing.

## 1. Point of View and value pitch

- **Point of view:** This repository is the authoritative bounded-context implementation for Lending & Payments Squad (`elms-lending`, `svc-ln-loan-lifecycle`) covering loan origination/lifecycle (`LN-*`) and the in-family E-Money Wallet Ledger (`LN-01..04`). It enforces strict single-family autonomy with zero runtime or event coupling to external bounded contexts such as Open Finance.
- **Business value:** Enables verified retail customers and mandate-bounded digital shopping/checkout journeys to open TRY/multi-currency e-money wallets, fund balances instantaneously via in-family card or bank-transfer rails, split checkout payments seamlessly across wallet balance + card fallback + shopping credit, and settle instant merchant refunds with deterministic ledger integrity.
- **Product value:** Consuming checkout, merchant settlement, and agent-assisted shopping experiences gain idempotent REST commands, integer minor-unit monetary accuracy, instant split-tender orchestration, and traceable W3C `traceparent` + CloudEvents auditability without cross-context shared databases.

## 2. Exposed services and contracts

The table below reflects [`api-manifest.yaml`](api-manifest.yaml) (`svc-ln-loan-lifecycle`). CI validates contract compliance, FAPI/DPoP security schemes, and OpenAPI compatibility on every PR.

| Service | Interface (REST / event / MCP) | Version | Exposure (public / partner / internal) | Spec (Swagger / OpenAPI / AsyncAPI / MCP) | ASP catalog |
|---|---|---|---|---|---|
| `loan-context` | REST (`OpenAPI 3.1`) | `1.0.0` | `internal` | [`api/openapi/loan-context.yaml`](api/openapi/loan-context.yaml) | `lend-loan-context` (ASP sync pending `PLT-76`) |
| `wallet-ledger` | REST (`OpenAPI 3.1`) | `1.0.0` | `internal` | [`api/openapi/wallet-ledger-v1.yaml`](api/openapi/wallet-ledger-v1.yaml) | `lend-wallet-ledger` (ASP sync pending `PLT-76`) |
| `wallet-ledger-events` | Event (`AsyncAPI 3.0`) | `1.0.0` | `internal` | [`api/asyncapi/wallet-ledger-v1.yaml`](api/asyncapi/wallet-ledger-v1.yaml) | `lend-wallet-ledger-events` (ASP sync pending `PLT-76`) |
| `lend-mandate-mcp` | REST + MCP JSON-RPC 2.0 (`OpenAPI 3.1`) | `1.0.0` | `internal` | [`api/openapi/lend-mandate-mcp-v1.yaml`](api/openapi/lend-mandate-mcp-v1.yaml) | `lend-mandate-mcp` (ASP sync pending `PLT-76`) |
| `lend-mandate-mcp-events` | Event (`AsyncAPI 3.0`) | `1.0.0` | `internal` | [`api/asyncapi/lend-mandate-mcp-v1.yaml`](api/asyncapi/lend-mandate-mcp-v1.yaml) | `lend-mandate-mcp-events` (ASP sync pending `PLT-76`) |
| `cashback-card-qr` | REST (`OpenAPI 3.1`) | `1.0.0` | `internal` | [`api/openapi/cashback-card-qr-v1.yaml`](api/openapi/cashback-card-qr-v1.yaml) | `lend-cashback-card-qr` (ASP sync pending `PLT-76`) |
| `cashback-card-qr-events` | Event (`AsyncAPI 3.0`) | `1.0.0` | `internal` | [`api/asyncapi/cashback-card-qr-v1.yaml`](api/asyncapi/cashback-card-qr-v1.yaml) | `lend-cashback-card-qr-events` (ASP sync pending `PLT-76`) |
| `credit-compliance-underwriting` | REST (`OpenAPI 3.1`) | `1.0.0` | `internal` | [`api/openapi/credit-compliance-underwriting-v1.yaml`](api/openapi/credit-compliance-underwriting-v1.yaml) | `lend-credit-compliance-underwriting` (ASP sync pending `PLT-76`) |
| `credit-compliance-underwriting-events` | Event (`AsyncAPI 3.0`) | `1.0.0` | `internal` | [`api/asyncapi/credit-compliance-underwriting-v1.yaml`](api/asyncapi/credit-compliance-underwriting-v1.yaml) | `lend-credit-compliance-underwriting-events` (ASP sync pending `PLT-76`) |

## 3. ASP registration (Api-Souq-Plus)

- **Manifest:** [`api-manifest.yaml`](api-manifest.yaml) (in-repo canonical service manifest).
- **Last registered:** Pending centralized `PLT-76` GitHub App rollout — contracts and `api-manifest.yaml` are staged in-repo; no bulk push to `COPUR/Api-Souq-Plus` is performed from this PR.
- **How it stays current:** Once `PLT-76` automation is enabled for `LEND`, pushes to `main` and release tags will synchronize `api-manifest.yaml` and OpenAPI 3.1 / AsyncAPI 3.0 specs idempotently to the `COPUR/Api-Souq-Plus` catalog.

## 4. Architecture Vision (BDAT)

- **Vision last reviewed:** `2026-12-05 Europe/Istanbul` — Business: `business-architect` (requested); Data: `data-architect` (requested); Application: `application-architect`; Technology: `technology-architect` (requested); Pipeline: `cicd-devsecops` (requested). Next review due `2027-03-05`.
- **ADRs and diagrams:** Core Architecture & Cell Plan in [`docs/architecture/CELL_BASED_ARCHITECTURE_IMPLEMENTATION_PLAN.md`](docs/architecture/CELL_BASED_ARCHITECTURE_IMPLEMENTATION_PLAN.md).

```mermaid
flowchart LR
    Client["Checkout / Origination / Agent Channel (DPoP + FAPI + Mandate)"] -->|"REST + Idempotency-Key + traceparent"| API["WalletController & CreditComplianceController (loan-infrastructure)"]
    API -->|"Wallet Commands"| App["WalletLedgerService (loan-application)"]
    API -->|"LN-18 Tax/APR & LN-20 Underwriting"| CompApp["TurkishCreditComplianceService & CashFlowUnderwritingService (loan-application)"]
    App -->|"Enforces Invariants"| Dom["WalletAccount Aggregate (loan-domain)"]
    CompApp -->|"BSMV/KKDF/APR & Cash-Flow Score"| CompDom["TurkishCreditComplianceCalculator & CashFlowUnderwritingEngine (loan-domain)"]
    CompApp -->|"Reads In-Family History Only"| WalletLoanRepos["WalletRepository & LoanRepository"]
    App -->|"Transactional CloudEvents Outbox"| Outbox["KafkaWalletOutboxAdapter & KafkaComplianceOutboxAdapter"]
    CompApp -->|"Broker-ACK Outbox"| Outbox
    Outbox -->|"ce_id, ce_type, traceparent, mandateid"| Kafka["Kafka Topics: evt.acc.* / evt.wallet.* / evt.ln.pre-contract-disclosed.v1 / evt.rsk.*"]
```

### 4.1 Business (owner: business-architect)

- **Current state:** Supports `LN-01..04` e-money wallet capabilities, `LN-15` campaign cashback earn/clawback directly to wallet ledger, `LN-16` tokenized virtual card issuing, instant freeze, EMV contactless & EMVCo `TR.COM.BKM` TR-QR POS authorization, capture, and settlement-failure rollback compensation, `LN-18` (Turkish consumer-credit `BSMV`, `KKDF`, effective `APR` disclosure, and 14-day withdrawal pre-contract form), `LN-20` (thin-file cash-flow underwriting using strictly in-family `WalletAccount` + `LoanInstallment` repayment history under explicit consent), **plus** `ELMS-37` (`LN-J-MCP`) family-local agent mandate policies (per-tx/daily/monthly `BigInteger` caps, counterparty allow-list, expiry, revocation, HITL threshold + default-deny timeout) and guarded Wallet/Lending MCP tools (`lend_wallet_transfer`, `lend_wallet_split_checkout`, `lend_loan_offer_quote`, `lend_loan_offer_accept`, `lend_loan_underwriting_check`) isolated strictly inside `LEND`.
- **Target vision:** Full `LEND` capability coverage (`LN-01..20`) where loan origination, Turkish statutory credit compliance, instant shopping credit, e-money wallet ledger, cashback/card/QR POS, and collection states operate seamlessly inside a cell-resilient bounded context with autonomous agent mandate guardrails (`LN-J1..J4`).
- **Gaps:** External Open Finance payment initiation rails remain intentionally decoupled outside this bounded context; persistent RDBMS outbox relay, Flyway DDL for wallet/card/disclosure/assessment/mandate tables, scheduled mandate expiry reconciliation, and legal/tax sign-off of default `BSMV`/`KKDF` rates per product sub-code remain open for subsequent hardening waves.

### 4.2 Data (owner: data-architect)

- **Current state:** Owns `WalletAccount` aggregate, immutable `WalletLedgerEntry` append-only records (`CREDIT_TOP_UP`, `DEBIT_CHECKOUT`, `CREDIT_REFUND`, `CREDIT_CASHBACK`, `DEBIT_CASHBACK_CLAWBACK`, `DEBIT_POS_CAPTURE`, `CREDIT_POS_REFUND`), `SplitTenderAllocation`, `CashbackGrant`, `VirtualCard` (SHA-256 `tokenizedPanHash` + masked PAN only, zero raw PAN/CVV), `PosTransaction`, `PreContractDisclosure` (exact `BigInteger` minor-unit installment tax schedule), `CashFlowUnderwritingAssessment`, `LendAgentMandate`, and `HitlApprovalRequest` entities using integer minor-unit amounts + ISO 4217 currency. Zero PII in logs or outbox headers (`customerRef` pseudonymous reference only; KVKK/GDPR data minimization). Publishes AsyncAPI 3.0 CloudEvents (`evt.acc.account.v1`, `evt.wallet.*`, `evt.card.*`, `evt.ln.pre-contract-disclosed.v1`, `evt.rsk.risk.v1`, `evt.rsk.underwriting-denied.v1`, `evt.lend.mandate.*`, `evt.lend.mcp.*`).
- **Target vision:** PostgreSQL-backed double-entry ledger, card/POS, compliance disclosure, underwriting audit, and agent mandate tables + transactional outbox table with schema-registry-backed Avro/JSON Schema evolution and KVKK retention/erasure automation.
- **Gaps:** Flyway PostgreSQL DDL migration for wallet/card/compliance/underwriting/mandate tables and Debezium/poller relay implementation tracked for persistence follow-up wave.

### 4.3 Application (owner: application-architect)

- **Current state:** Strict Hexagonal / Clean Architecture across `shared-kernel`, `loan-domain`, `loan-application`, and `loan-infrastructure` enforced by ArchUnit tests (`LoanDomainArchitectureTest`, `LoanApplicationArchitectureTest`) and boundary tests (`WalletContractsAndBoundaryTest`, `CardQrContractsAndManifestTest`, `CreditComplianceContractsAndBoundaryTest`). Exposes `WalletController`, `CardQrCashbackController`, `CreditComplianceController`, and guarded `LendMcpController` (`/api/v1/lend/mcp/**` REST + JSON-RPC 2.0) returning typed records and RFC 9457 `application/problem+json`, mandatory 24h `Idempotency-Key` SHA-256 replay/conflict guard (`409`) + failure persistence (`@Transactional(noRollbackFor = ...)`), non-zero W3C `traceparent`, `X-FAPI-Interaction-ID`, `X-Agent-Mandate-ID` server-side enforcement, fail-closed RS256 JWT + RFC 9449 DPoP (`CWE-347` safe), and synchronous broker-ACK wait on Kafka outbox dispatch.
- **Target vision:** Full OpenAPI 3.1 + AsyncAPI 3.0 contract-driven generation/linting, >85% unit/slice/contract coverage across all modules, and consumer-driven contract verification across `LEND` consumers.
- **Gaps:** Production PostgreSQL JPA persistence and Testcontainers end-to-end integration tests planned in next persistence wave.

### 4.4 Technology (owner: technology-architect; cicd-devsecops for the pipeline)

- **Current state:** Java 23 toolchain, Gradle 9.x multi-module build, Spring Boot `3.3.6`, `nimbus-jose-jwt:10.9.1`, MapStruct `1.6.3`, ArchUnit `1.4.1`, JaCoCo `0.8.14` enforcing `>= 85%` line coverage across `loan-domain`, `loan-application`, and `loan-infrastructure` (`wallet/**`, `mcp/**`, `cardqr/**`, `compliance/**`). CI enforces Redocly OpenAPI 3.1 lint, `oasdiff` breaking-change checks, FAPI/DPoP contract guard, controller typed-DTO checks, local-path/secret hygiene scans, `gitleaks`, and `cvedetector-scan`. Zero hardcoded secrets or keys (environment/vault-driven config only via `CREDIT_JWT_PUBLIC_KEY_PEM`).
- **Target vision:** Cell-isolated Kubernetes deployment with mTLS/SPIFFE workload identity, OTel trace/metrics export (`p95 < 300ms`), signed container images, and automated DevSecOps promotion gates.
- **Gaps:** Helm/ArgoCD manifests and live Kafka cluster integration tests are staged outside this core service repo.

## 5. Domain position, rules, KPIs and compliance

- **Domain position:** `LEND` / `Core Banking Loan & Wallet` / `svc-ln-loan-lifecycle`. Upstream/downstream neighbors communicate exclusively via OpenAPI 3.1 commands and AsyncAPI 3.0 CloudEvents (`Published Language`); zero shared DB tables and zero Open Finance runtime dependencies.
- **Key business rules:**
  - `LN-01`: Wallet opening requires `kycLevel == VERIFIED`; initial balance is `0` minor units in a single wallet currency.
  - `LN-02`: Top-up accepts strictly in-family `CARD` or `BANK_TRANSFER` rails, enforces matching currency and positive minor-unit amounts, and appends immutable `CREDIT_TOP_UP` ledger entries.
  - `LN-03`: Checkout split tender debits available wallet balance first, allocates remaining amount to `cardFallback` then `shoppingCredit`, and fails atomically (`422`) when combined caps fall short.
  - `LN-04`: Instant refund/cancel back to wallet (`CREDIT_REFUND`, `evt.wallet.refunded.v1`).
  - `LN-15`: Cashback rewards calculate category basis points via `BigInteger` half-up (`<= 50,000` minor-unit per-tx cap), credit `WalletAccount` directly, reject duplicate order grants (`409`), and support bounded `campaignId`-validated clawbacks with explicit shortfall tracking (`clawbackShortfallReceivableMinorUnits`).
  - `LN-16`: Virtual cards issue with SHA-256 `tokenizedPanHash` + masked PAN, per-tx/daily UTC spend limits, instant freeze, EMV/`TR_QR` (`000201...TR.COM.BKM` + Tag `63` CRC-16/CCITT) authorization with atomic wallet holds & rollback compensation (`502`), wallet-first capture settlement, and broker-ACK Kafka outbox relay.
  - `LN-18`: Turkish consumer-credit compliance computes statutory **BSMV** (`bsmvBps`, configurable statutory default `1500` bps on consumer/shopping interest & fees per Law No. 6802 Art. 33 / Presidential Decision 7345) and **KKDF** (`kkdfBps`, configurable statutory default `1500` bps on consumer/shopping interest per Decree 2010/974), `0` bps for `HOUSING_EXEMPT`, exact kuruş-level `BigInteger` amortization, effective annual percentage rate (**APR** / *Yıllık Maliyet Oranı*), and 14-day statutory withdrawal notice (*Law No. 6502 Art. 24*). Emits `evt.ln.pre-contract-disclosed.v1`.
  - `LN-20`: Cash-flow underwriting computes deterministic `0..1000` creditworthiness score and `APPROVED` / `MANUAL_REVIEW` / `DECLINED` decisioning **strictly from in-family `WalletRepository` (`CREDIT_TOP_UP`, `DEBIT_CHECKOUT`, `CREDIT_REFUND`) and `LoanRepository` (`LoanInstallment`) history** (`t65u`: zero cross-family calls). Fails closed (`403`) on missing wallet-history consent or violated mandate while persisting an audit denial record and `evt.rsk.underwriting-denied.v1`.
  - `LN-J-MCP`: Family-local agent mandate policies (per-tx/daily/monthly `BigInteger` caps, counterparty allow-list, expiry, revocation, HITL threshold + default-deny timeout) and guarded Wallet/Lending MCP tools (`lend_wallet_transfer`, `lend_wallet_split_checkout`, `lend_loan_offer_quote`, `lend_loan_offer_accept`, `lend_loan_underwriting_check`) isolated strictly inside `LEND`.
  - Cross-cutting: Mandatory 24h `Idempotency-Key` SHA-256 replay/conflict (`409`), `X-Agent-Mandate-ID` spend cap & revocation (`403`), non-zero W3C `traceparent` + CloudEvents headers (`ce_id`, `ce_type`, `traceparent`, `mandateid`).
- **KPIs:** Ledger & underwriting command `p95 < 300ms`, idempotency conflict integrity `100%`, unit/contract line coverage `>= 85%`, zero cross-context leakage.
- **Regulatory notes & counsel/tax verification items:** Built for KVKK/GDPR data minimization (no PII in events/logs), FAPI 2.0 interaction traceability (`X-FAPI-Interaction-ID` + `DPoP`), and RFC 9457 structured error payloads; default `BSMV`/`KKDF` parameters are externalized in `TurkishCreditTaxPolicy` and surfaced in every `PreContractDisclosureResponse` (`counselVerificationItems`) alongside explicit counsel verification points before commercial product launch:
  1. Confirm product-level `BSMV` (`Law No. 6802 Art. 33`) & `KKDF` (`Decree 2010/974`) rates for merchant BNPL / shopping credit vs cash consumer loans.
  2. Confirm `KKDF` exemption on one-time origination/allocation fees under current GIB circulars (`kkdfAppliesToOriginationFee`).
  3. Confirm early-payoff partial `BSMV`/`KKDF` refund rounding policy under Law No. 6502 Art. 27.
- **Requirements:** Kaneo `ELMS-30` (`LN-01..04`), `ELMS-33` (`LN-15/16`), `ELMS-34` (`LN-18`, `LN-20`), `ELMS-37` (`LN-J-MCP`).
- **Business-depth rating:** `3 / 5` (preliminary self-assessment) — awaiting `business-architect` & BDAT layer owner review on `2026-12-05`.

## Reference & Cell-Based Architecture

- [Repository Documentation](./docs)
- [Contributing Guide](CONTRIBUTING.md)
- [Enterprise Architecture Hub](https://github.com/COPUR/fintechbankx-governance-architecture-enablement-enterprise-architecture)

<!-- cell-architecture-start -->
## Cell-Based Architecture

This repository participates in the FinTechBankX cell-based resilience program.

- Plan: [Cell-Based Architecture Implementation Plan](docs/architecture/CELL_BASED_ARCHITECTURE_IMPLEMENTATION_PLAN.md)
- Backlog: [Cell Architecture Backlog Board](docs/project-management/CELL_ARCHITECTURE_BACKLOG_BOARD.md)
<!-- cell-architecture-end -->
