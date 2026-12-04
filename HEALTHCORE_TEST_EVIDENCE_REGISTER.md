# OPES HealthCore — Test Evidence Register

## Repair candidate verification

| Check | Evidence |
| --- | --- |
| Release build and pack isolation | [PR #45](https://github.com/exerateanalytical/resuseable-emr-ehr-hie-features/pull/45) tracks the candidate. Check status and commit hashes on each linked GitHub Actions run. |
| PostgreSQL consumer runtime | [Standalone consumer release workflow](https://github.com/exerateanalytical/resuseable-emr-ehr-hie-features/actions/runs/47429310617) executes all eleven apps individually. Each example provides a PostgreSQL integration test. The structural job checks test presence. |
| Host schema and migration replay | Local Java 25 and Testcontainers validation applied 56 host Liquibase changesets on PostgreSQL, 53 on SQL Server, and 52 on MySQL. Flyway reached version 2 on all three. Neither migration tool applied additional changes on replay. All eight packs applied and replayed on isolated PostgreSQL databases. |
| Mobile | Android compilation and JVM tests plus iOS simulator framework linking are configured in [the CI workflow](https://github.com/exerateanalytical/resuseable-emr-ehr-hie-features/actions/workflows/ci.yml). Physical-device storage protection and clinical acceptance still require evidence. |

## A. Implemented Automated Test Suites (70 JUnit 5 Suites + 2 KMP Suites + 11 Example Smoke Tests & Scripts)

### 1. New Universal SDK, Clinical Journey, Departmental Queue, Data-Driven Fixture & Industry Pack Isolation Test Suites (19 New Suites)
| Test Suite | Module | Verified Behavior / Governance Rules |
|---|---|---|
| `PatientJourneyEndToEndAcceptanceTest` | `healthcore-testing` | Implements all 10 required Section 12 automated acceptance tests (**Tests A through J**): returning MPI outpatient, full 23-step OPD journey with parallel lab/imaging/pharmacy, emergency `EMERGENCY_OVERRIDE`, unpaid non-emergency financial hold & release, critical result escalation to fallback clinician, concurrent orders & amended result reopening, duplicate event replay idempotency, 16-thread ticket allocation & 8-worker atomic claim contention, cross-facility security & anti-placeholder notification privacy, restart recovery, plus JSON deserialization of all 6 workflow definitions |
| `QueueManagementServiceTest` | `healthcore-starter-queue-management` | Standalone unit & concurrency tests for atomic ticket allocation (`PESSIMISTIC_WRITE`), double-claim conflict rejection, financial hold separation, department transfer, queue pause/resume, and privacy-minimized waiting-room status |
| `PatientJourneyPostgresIT` | `healthcore-quickstart-host` | Real PostgreSQL 16 Testcontainers integration test (`@Tag("multidb-it")`) verifying Liquibase execution of `002-clinical-journey-contracts.xml` & `001-queue-management.xml`, all 8 new tables, database `UNIQUE` idempotency enforcement, and durable persistence across fresh connections |
| `WorkflowVerificationServiceTest` | `healthcore-testing` | Verifies programmatic execution and SLF4J `[PASS]`/`[FAIL]` logging of all 9 documented core README workflows after `HealthCoreDataFixture` seeding, isolated single-workflow verification, and resilient failure reporting |
| `IndustryPackFixtureIsolationTest` | `healthcore-testing` | Verifies each of the 8 Industry Capability Packs initializes cleanly in strict isolation with `HealthCoreDataFixture` (supports `-Dhealthcore.pack=<pack>` CI matrix filtering) while asserting zero forbidden transitive leaks and clean `FacilityContext` teardown |
| `HealthCoreDataFixtureTest` | `healthcore-testing` | Verifies centralized ISO/HL7-compliant `HealthCoreDataFixture` seeding both new backend starters (`healthcore-starter-integration-ops`, `healthcore-starter-revenue-coding-claims`) in strict isolation and all 8 Reference Hospital consoles + both new starters end-to-end with guaranteed `FacilityContext` cleanup |
| `DataDrivenWorkflowFixtureLoaderTest` | `healthcore-persistence-core` | Loads and validates the canonical zero-PII JSON workflow dataset (`healthcore-standard-workflows-dataset.json`), enforces `syntheticOnly=true`, and rejects dangling referential keys |
| `CoreModulesDataDrivenTestFixtureTest` | `healthcore-quickstart-host` | Executes `CoreModulesDataDrivenTestFixture` end-to-end across all 14 core modules in topological workflow order, asserts populated IDs/counts, verifies `FacilityContext` cleanup, and tests inline custom dataset overrides |
| `CapabilityPackIsolationTest` | `healthcore-persistence-core` | Recursively resolves all 8 `packs/healthcore-pack-*/pom.xml` transitive graphs against `pack-manifest.json` `requiredModules`, `forbiddenTransitiveModules`, and asserts all 16+ required Section 5 manifest fields |
| `UniversalSdkContractsTest` | `healthcore-persistence-core` | Tests `CapabilityPackManifestContract.detectDependencyConflicts` (major version mismatch & pharmacy module conflict), `SpecialtyExtensionContract` (all 6 specialty templates + validation), and `EhrProvenanceReconciliationContract` (provenance SHA-256, privacy segmentation & multi-source conflict detection) |
| `PharmacyCommerceServiceTest` | `healthcore-starter-pharmacy-commerce` | Expired goods rejection, FEFO lot selection, controlled-substance independent witness gate, recall quarantine auto-skip, supplier & PO receipt, inter-branch stock transfers, stock adjustments, partial dispensing & refills, counseling notes, low-stock alerts |
| `DiagnosticsCoreServiceTest` | `healthcore-starter-diagnostics-core` | Diagnostic catalog with LOINC/UCUM/critical limits, referring partner intake, specimen rejection blocking release, IQC Westgard block, critical-value escalation + mandatory read-back acknowledgment, immutable result amendments, TAT SLA breach detection |
| `PharmaManufacturingServiceTest` | `healthcore-starter-pharma-manufacturing` | Maker-checker formula approval, line clearance gate before dispensing, dual-witness weighing, yield reconciliation, QA batch disposition & genealogy |
| `PharmaQmsServiceTest` | `healthcore-starter-pharma-qms` | Controlled SOP maker-checker, OOS hold blocking CoA issuance, CoA e-signature, critical CAPA effectiveness gate, complaint-to-recall escalation, equipment IQ/OQ/PQ calibration-expiry production gate, stability sample pull, supplier qualification gate, Product Quality Review (PQR) summary |
| `PharmaSerializationServiceTest` | `healthcore-starter-pharma-serialization` | GS1 AI string commissioning, 18-digit SSCC aggregation, cold-chain excursion hold blocking release, quarantine block, batch recall stopping shipments |
| `LifeSciencesLimsServiceTest` | `healthcore-starter-life-sciences-lims` | Ethics/IRB approval gate before sample registration, non-patient scientific samples (`CELL_LINE`), ELN maker-checker lock & immutability |
| `BiobankingServiceTest` | `healthcore-starter-biobanking` | Consent gate on intake, parent-child aliquot volume/freeze-thaw genealogy, MTA fulfillment, cascading donor consent withdrawal block |
| `GenomicsResearchServiceTest` | `healthcore-starter-genomics-research` | Sequencing Q30 >= 80% QC gate, SHA-256 VCF provenance verification, DAC dataset release |
| `ClinicalResearchServiceTest` | `healthcore-starter-clinical-research` | Eligibility + eConsent gate, eCRF open-query lock block, PI signature lock, SAE expedited reporting flag, Investigational Product (IP) dispensing + witness-signed destruction reconciliation, de-identified CDISC SDTM `DM`, CDASH/ADaM `ADSL`, and OMOP CDM 5.4 exports |

### 2. Pre-Existing Core, Clinical, Hospital, Revenue, Interop & Multi-DB Suites (51 JUnit Suites + 2 KMP Suites)
- Includes `MultiDbTestcontainersIT` (PostgreSQL 16, MSSQL 2022, MySQL 8.4 clean install + idempotent upgrade), `AuditRemediationRegressionTest`, `ExtendedWorkstationAndDrVerificationTest`, and all domain starter unit tests across all 41 original modules + `healthcore-mobile-kmp`.

### 3. Minimal Consumer Example Smoke Tests, Synthetic Seeds & Postman Collections (11 Examples)
- Every one of the 11 `examples/*` projects includes `WorkflowSmokeTest.java`, `docker-compose.yml`, `.env.example`, `seed/synthetic-dataset.json`, `api/postman-collection.json`, and `scripts/smoke-test.sh` (plus portable Liquibase master changelogs for Mode A/Mode C examples).

## B. Local Static & Structural Verification Executed in This Workspace
1. **XML Well-Formedness & Liquibase Include Audit**: Parsed 100% of `pom.xml` and Liquibase `.xml` changelogs (all 60 reactor modules + 8 pack masters + 5 Mode A example masters + 11 example POMs + `002-clinical-journey-contracts.xml` + `001-queue-management.xml`) and verified every `<include file="classpath:..."/>` target exists on disk.
2. **Versioned Machine-Readable Workflow JSON Audit**: Parsed and verified all 6 JSON workflow definitions under `healthcore-starter-workflow-engine/src/main/resources/workflows/definitions/` against all 27 fields of `WorkflowChecklistDefinition` (25 Section 9 attributes).
3. **16+ Field Pack Manifest Schema Audit**: Parsed 100% of `packs/*/src/main/resources/META-INF/healthcore/pack-manifest.json` and verified all 16+ required Section 5 keys and referenced doc/example paths exist.
4. **Transitive Pack Isolation Graph Verification**: Executed recursive transitive closure verification over all 8 pack POMs + all 60 module POMs matching `CapabilityPackIsolationTest` logic (including verifying all domain starter dependencies in `healthcore-testing/pom.xml` are `<optional>true</optional>`) — **0 forbidden cross-industry dependencies detected**.
5. **Java Lexer & Internal Import/Signature Audit**: Verified balanced syntax and internal `com.opeshealth.healthcore.*` import resolution across all Java sources including `healthcore-starter-queue-management`, `healthcore-starter-workflow-engine`, `healthcore-testing`, and `healthcore-quickstart-host`.
6. **No-TypeScript / Pure Java Guardrail**: Confirmed 0 `package.json`, `tsconfig.json`, or `vite.config.ts` files exist in the repository.

## C. External CI Verification Required for Release Sign-Off
Run on a JDK 25 + Maven 3.9+ + Docker runner (automated in `.github/workflows/ci.yml` and `.github/workflows/pack-isolation-and-test-suites.yml`):
1. `mvn -B -T 1C clean verify` (compiles all 63 modules & executes all 70 JUnit suites including `PatientJourneyEndToEndAcceptanceTest` Tests A–J, `QueueManagementServiceTest`, `HealthCoreDataFixtureTest`, `CapabilityPackIsolationTest`, and `UniversalSdkContractsTest`).
2. `mvn -B -pl healthcore-quickstart-host -am -Dit.test=MultiDbTestcontainersIT,PatientJourneyPostgresIT -Dfailsafe.failIfNoSpecifiedTests=false verify` (PostgreSQL 16, SQL Server 2022, MySQL 8.4).
3. Independent build of each `examples/*` project after `mvn install -DskipTests`.
