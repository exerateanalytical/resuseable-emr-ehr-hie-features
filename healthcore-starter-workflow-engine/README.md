# Opes HealthCore Composable Clinical & HIE Workflow Engine Starter

## 1. Purpose
Opes HealthCore module `healthcore-starter-workflow-engine`.

## 2. Implemented Capabilities
- Primary components: `WorkflowEngineAutoConfiguration`, `WorkflowGatewayController`, `WorkflowOrchestrationService`
- Production Java source files: 5
- Strict Pure Java 25 + Spring Boot 4.0 auto-configuration (`AutoConfiguration.imports`) with zero Node.js/TypeScript dependencies.

## 3. Explicitly Unsupported Capabilities
- Does not claim autonomous clinical diagnosis, autonomous prescribing, or regulatory certification out-of-the-box.
- Does not bypass tenant facility isolation, RBAC/ABAC method security, or Liquibase schema governance.

## 4. Domain Model
- JPA Entities: `WorkflowDefinitionEntity`, `WorkflowEngineAutoConfiguration`, `WorkflowInstanceEntity`, `WorkflowStepLogEntity`
- Relational Tables: `hc_workflow_definitions`, `hc_workflow_instances`, `hc_workflow_step_logs`

## 5. Database Migrations
Sole migration authority: **Liquibase** (portable `${uuid_type}`, `${ts_type}`, `${clob_type}`, `${bool_type}` across PostgreSQL, SQL Server, and MySQL).
- `src/main/resources/db/changelog/workflow/001-workflow-engine.xml`

## 6. REST APIs
- `GET /api/v1/workflows/catalog`
- `GET /api/v1/workflows/definitions`
- `GET /api/v1/workflows/instances/active`
- `GET /api/v1/workflows/instances/{instanceId}/timeline`
- `POST /api/v1/workflows/catalog/seed`
- `POST /api/v1/workflows/definitions`
- `POST /api/v1/workflows/instances/{instanceId}/transition`
- `POST /api/v1/workflows/instances`

## 7. FHIR or HL7 Mappings
- Standards footprint: ASTM, FHIR R4, HL7 v2, IHE

## 8. Authorization Model
- Enforces Spring Security OIDC/OAuth2 resource-server authorities with zero `or isAuthenticated()` fallback bypasses:
- `hasAuthority('PERM_encounter:sign') or hasAuthority('PERM_lab:verify') or hasAuthority('PERM_rx:dispense') or hasAuthority('PERM_chw:visit:write') or hasAuthority('PERM_facility:manage')`
- `hasAuthority('PERM_facility:manage') or hasAuthority('PERM_system:admin')`
- `hasAuthority('PERM_facility:manage') or hasAuthority('PERM_template:publish') or hasAuthority('PERM_system:admin')`
- `hasAuthority('PERM_patient:read') or hasAuthority('PERM_audit:read')`
- `hasAuthority('PERM_patient:read') or hasAuthority('PERM_chw:visit:write') or hasAuthority('PERM_facility:manage')`
- `hasAuthority('PERM_patient:read') or hasAuthority('PERM_encounter:sign') or hasAuthority('PERM_chw:visit:write') or hasAuthority('PERM_facility:manage')`

## 9. Tenant Scope
- Strictly scoped by authenticated `FacilityContext` (`facility_id`) and Hibernate `facilityFilter` / PostgreSQL Row-Level Security (RLS) policies where relational persistence is used.

- Direct service consumers of `listActiveByFacility` and `listDefinitions` must supply the same non-null facility as the trusted active context. Missing or mismatched context is denied before repository access; foreign, null or ineligible returned rows deny the entire listing rather than exposing partial results. Existing REST permission checks remain required. This is a service-level guard, not proof of database RLS or HTTP authorization.

- Custom definition publication requires a matching trusted facility before lookup. A previous version must belong to that facility, match the canonical workflow code and be active before deactivation. Existing REST publication permissions remain required; concurrent publication, actor attribution and database transaction isolation are separate verification obligations.

- Catalog seeding requires a matching trusted facility before lookup. All existing active definitions must match the requested facility and template code before any missing template is inserted. Existing custom versions are preserved. Sequential idempotency is covered by synthetic service tests; concurrent seeding and database rollback remain separate verification obligations.

- Workflow start and transition graph resolution require a matching trusted facility before definition lookup. A returned custom graph must match that facility and canonical workflow code and be active; inconsistent records are denied before parsing, mutation, hooks, audit logs or outbox writes, not replaced with a built-in fallback. Built-in fallback remains available when no custom definition exists. Patient ownership, actor attribution, version pinning and database isolation remain separate verification obligations.

- Signed-order routing requires a matching trusted facility before the idempotency lookup, including when no child workflow is configured. A replay must match the persisted facility, key, patient, encounter, order, parent, target department and external pharmacy code. Mismatches deny access without routing writes, billing evaluation, child workflow or outbox activity. This is not full signed-payload binding, patient ownership proof or concurrent replay assurance.

- Payment release requires matching trusted facility and non-null order before lookup, a non-null outcome and a non-blank idempotency key. Returned routing rows must match facility and order; existing processed events must match facility, key and ServiceCleared type. Inconsistent rows fail closed before writes. This does not bind the receipt to an order or outcome, establish payment authority, or prove concurrent settlement integrity; durable payload binding and database tests remain required.

## 10. Audit Events
- `WORKFLOW_DEFINE_CUSTOM`, `WORKFLOW_SEED_CATALOG`, `WORKFLOW_START`, `WORKFLOW_TRANSITION`

## 11. Configuration
- Auto-configured via Spring Boot `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
- Secrets and external endpoint credentials must be injected via environment variables or secret manager (never hardcoded).

## 12. Deployment Requirements
- Java 25 LTS runtime, Spring Boot 4.0+, and Liquibase-managed PostgreSQL 16+ (primary), Microsoft SQL Server, or MySQL 8.4+.

## 13. Failure Behavior
- Fails closed on missing `FacilityContext`, invalid clinical/regulatory inputs, schema violations, or missing authorization authorities (`400`, `403`, `404`, `409`, `503` ProblemDetails responses).

## 14. Clinical Validation Status
- Engineering implementation complete; independent hospital clinical safety review, local formulary/protocol validation, and jurisdictional certification are required prior to live patient care.

## 15. Test Evidence
- `WorkflowOrchestrationServiceTest` (unit/contract JUnit 5 test suite)

## 16. Known Limitations
- Live Maven (`mvn -B clean verify`) and multi-database Testcontainers execution require a JDK 25 + Docker CI runner; see repository `docs/KNOWN_LIMITATIONS_REGISTER.md` for global boundaries.
