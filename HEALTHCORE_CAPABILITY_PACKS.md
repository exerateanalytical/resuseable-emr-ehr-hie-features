# OPES HealthCore — Eight Composable Industry Capability Packs

OPES HealthCore is architected as **8 composable Industry Capability Packs** built from independently installable Spring Boot 4 starters—NOT eight separate monoliths. Every pack carries a full **16+ field machine-readable manifest** (`META-INF/healthcore/pack-manifest.json`), a dedicated portable Liquibase master changelog (`PostgreSQL 16+` / `MSSQL 2022+` / `MySQL 8.4+`), and transitive isolation verification via `CapabilityPackIsolationTest`.

| Pack # | Maven Artifact | Target Industry | Pack Manifest | Pack Liquibase Master | Minimal Example(s) |
|---|---|---|---|---|---|
| **PACK 01** | `healthcore-pack-pharmacy` | Independent Retail, Community, Wholesale & Chain Pharmacies | `packs/healthcore-pack-pharmacy/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-pharmacy-master.xml` | `examples/standalone-pharmacy` |
| **PACK 02** | `healthcore-pack-diagnostics` | Medical Laboratories, Radiology Centers & Combined Diagnostic Centers | `packs/healthcore-pack-diagnostics/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-diagnostics-master.xml` | `examples/diagnostic-laboratory`, `examples/radiology-center` |
| **PACK 03** | `healthcore-pack-pharma-manufacturing` | Pharmaceutical Manufacturing, QC/QMS & GS1 Serialization/GDP | `packs/healthcore-pack-pharma-manufacturing/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-pharma-manufacturing-master.xml` | `examples/pharma-manufacturing` |
| **PACK 04** | `healthcore-pack-life-sciences` | Research LIMS/ELN, ISO 20387 Biobanks, Genomics & Clinical Trials (EDC) | `packs/healthcore-pack-life-sciences/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-life-sciences-master.xml` | `examples/life-sciences-lims`, `examples/biobank`, `examples/clinical-research` |
| **PACK 05** | `healthcore-pack-emr` | Outpatient Clinics, Physician Practices & Specialty Clinics | `packs/healthcore-pack-emr/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-emr-master.xml` | `examples/outpatient-emr` |
| **PACK 06** | `healthcore-pack-ehr` | Multi-Site Longitudinal EHR & IPS Portability Custodians | `packs/healthcore-pack-ehr/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-ehr-master.xml` | `examples/longitudinal-ehr` |
| **PACK 07** | `healthcore-pack-his` | Composable Hospital HIS (5 Profiles: Outpatient, General, Multispecialty, Tertiary, Multi-Facility Network) | `packs/healthcore-pack-his/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-his-master.xml` | `examples/hospital-his` |
| **PACK 08** | `healthcore-pack-hie` | Regional & National Health Information Exchanges | `packs/healthcore-pack-hie/src/main/resources/META-INF/healthcore/pack-manifest.json` | `db/changelog/packs/pack-hie-master.xml` | `examples/regional-hie` |

---

## Explicit Functionality Maturity Breakdown (Directive Section 15 Disclosure)

Per Directive Section 15, OPES HealthCore explicitly separates **Existing**, **Newly Implemented**, **Partially Implemented**, and **Planned** capabilities:

| Maturity Category | Modules / Capabilities | Exact Scope & Notes |
|---|---|---|
| **Reference host and existing starters** | See the [module catalog](docs/modules/MODULE_CATALOG.md) for artifact names, dependencies and implementation status. | The host is `healthcore-quickstart-host`. Maternal and child health, chronic programs, central supply chain, quality accreditation, and provider notifications require further standalone starter work. |
| **Newly Implemented (Universal SDK Expansion & 8 Packs)** | 9 standalone domain starters (`pharmacy-commerce`, `diagnostics-core`, `pharma-manufacturing`, `pharma-qms`, `pharma-serialization`, `life-sciences-lims`, `biobanking`, `genomics-research`, `clinical-research`), 8 composable packs (`packs/healthcore-pack-*`), 11 minimal standalone examples (`examples/*` with `seed/`, `api/`, `scripts/`), core SDK contracts (`CapabilityPackManifestContract` conflict detector, `SpecialtyExtensionContract`, `EhrProvenanceReconciliationContract`), full 20-section pack & module guides, workflow/form/report specs, and Cameroon/CEMAC regional guide | Complete Java 25 source, portable Liquibase `001`/`002` migrations, REST controllers, SPIs, and unit/isolation tests implemented and statically verified. |
| **Partially Implemented (Requires External Site/Vendor Integration)** | Live hardware/device drivers (RS-232/TCP analyzer bridges, fiscal POS printers, cryo-probe telemetry gateways), national HIE/EMVS/DSCSA VRS certified B2B connectors, and bulk FASTQ/BAM object storage buckets | Core SPI hooks, metadata models, SHA-256 provenance, and HL7/ASTM/DICOM/EPCIS/FHIR contracts are implemented; physical site drivers and regulatory network credentials must be plugged in per deployment. |
| **Planned (Post-v1.0 Roadmap / External Validation)** | Live CI runtime test execution on JDK 25 + Testcontainers multi-DB matrix (`.github/workflows/ci.yml`), external accredited third-party conformance/certification audits (ISO 15189, ISO 20387, WHO/EU GMP CSV, IHE Connectathon), and additional country adapter starters beyond Cameroon/CEMAC (`cm-cemac`) | Clearly tracked in `HEALTHCORE_TEST_EVIDENCE_REGISTER.md` and `HEALTHCORE_STANDARDS_APPLICABILITY_MATRIX.md`. |

---

## Composing Individual Starters Without a Full Pack
Any developer may import `healthcore-bom` and install a single starter directly (Mode A) or combine a minimal subset (Mode C) without pulling unrelated modules. Examples `life-sciences-lims`, `biobank`, `clinical-research`, `diagnostic-laboratory`, and `radiology-center` explicitly demonstrate Mode A/Mode C minimal composition with self-contained portable Liquibase master changelogs.
