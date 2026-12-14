/*
 * Copyright (c) 2026 Opes Health Systems (https://www.opeshealthsystems.com)
 *
 * Author: Jude Nshome — Opes Health Systems
 * Email: nshome@opesware.com
 * Organization: Opes Health Systems, Douala, Cameroon
 *
 * Licensed under the Opes HealthCore Enterprise SDK License.
 */
package com.opeshealth.healthcore.quickstart.service;

import ca.uhn.fhir.context.FhirContext;
import com.opeshealth.healthcore.emr.domain.EmrEntities.EncounterEntity;
import com.opeshealth.healthcore.quickstart.domain.EncounterRepository;
import com.opeshealth.healthcore.quickstart.domain.ObservationEntity;
import com.opeshealth.healthcore.quickstart.domain.ObservationRepository;
import com.opeshealth.healthcore.quickstart.service.FhirAuditLoggingService.FhirAccessAuditCommand;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.ClinicalSegmentItem;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.ConfidentialityLevel;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.FhirConsentDirective;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.SegmentedAccessEvaluationResult;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.SensitivityCategory;
import com.opeshealth.healthcore.security.audit.ClinicalAudit;
import com.opeshealth.healthcore.service.PatientService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Consent;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Meta;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

/**
 * HL7 FHIR R4 {@code Patient/{id}/$everything}, {@code Encounter/{id}/$everything}, and
 * Patient Compartment Search Portability Service.
 *
 * <p>Exports a complete longitudinal patient chart or encounter bundle for clinical handovers,
 * hospital migrations, and GDPR Article 20 / HIPAA Right of Access portability while enforcing
 * HL7 DS4P confidentiality segmentation and Break-the-Glass ({@code ETREAT}) overrides.</p>
 *
 * @author Jude Nshome — Opes Health Systems (nshome@opesware.com)
 */
@Service
public class FhirChartPortabilityService {

    private static final FhirContext FHIR_R4 = FhirContext.forR4();

    public record ChartEverythingExportResponse(
            UUID bundleId,
            String scope,
            UUID rootResourceId,
            UUID patientId,
            int totalResourcesExported,
            int redactedSensitiveResourcesCount,
            boolean breakTheGlassApplied,
            Map<String, Integer> resourceCountsByType,
            List<String> ds4pSecurityLabels,
            String fhirBundleJson,
            Instant generatedAt
    ) {}

    private final PatientService patientService;
    private final EncounterRepository encounterRepository;
    private final ObservationRepository observationRepository;
    private final ConsentService consentService;
    private final FhirAuditLoggingService fhirAuditLoggingService;

    @Autowired
    public FhirChartPortabilityService(
            @Autowired(required = false) PatientService patientService,
            @Autowired(required = false) EncounterRepository encounterRepository,
            @Autowired(required = false) ObservationRepository observationRepository,
            @Autowired(required = false) ConsentService consentService,
            @Autowired(required = false) FhirAuditLoggingService fhirAuditLoggingService) {
        this.patientService = patientService;
        this.encounterRepository = encounterRepository;
        this.observationRepository = observationRepository;
        this.consentService = consentService;
        this.fhirAuditLoggingService = fhirAuditLoggingService;
    }

    /**
     * Executes HL7 FHIR R4 {@code Patient/{id}/$everything} with optional {@code _type},
     * {@code _since} filters and DS4P / Break-the-Glass privacy enforcement.
     */
    @ClinicalAudit(action = "FHIR_PATIENT_EVERYTHING_EXPORT", resourceType = "Patient")
    public ChartEverythingExportResponse exportPatientEverything(
            UUID patientId,
            String actorId,
            String breakTheGlassToken,
            Set<String> allowedResourceTypes,
            Instant sinceInstant) {

        if (patientId == null) {
            throw new IllegalArgumentException("patientId is required for Patient/$everything");
        }

        UUID facilityId = requireFacility();
        if (consentService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chart consent service unavailable");
        }
        UUID bundleId = UUID.randomUUID();
        Bundle bundle = new Bundle();
        bundle.setId(bundleId.toString());
        bundle.setType(BundleType.SEARCHSET);
        bundle.setTimestamp(new Date());

        Map<String, Integer> counts = new LinkedHashMap<>();
        List<ClinicalSegmentItem> sensitivityCandidates = new ArrayList<>();
        Map<String, Resource> stagedResourcesByKey = new LinkedHashMap<>();

        // 1. Root Patient resource
        Patient patient = resolvePatientResource(patientId, facilityId);
        if (isTypeAllowed("Patient", allowedResourceTypes)) {
            stagedResourcesByKey.put("Patient/" + patientId, patient);
            sensitivityCandidates.add(new ClinicalSegmentItem(
                    patientId.toString(), "Patient", "Patient Demographics", null, ConfidentialityLevel.N));
        }

        // 2. Patient Encounters
        if (isTypeAllowed("Encounter", allowedResourceTypes) && encounterRepository != null) {
            encounterRepository.findByFacilityIdAndPatientIdOrderByStartedAtDesc(facilityId, patientId).stream()
                    .filter(e -> facilityId.equals(e.getFacilityId()) && patientId.equals(e.getPatientId()))
                    .filter(e -> sinceInstant == null || e.getStartedAt() == null || !e.getStartedAt().isBefore(sinceInstant))
                    .forEach(encEntity -> {
                        Encounter enc = toFhirEncounter(encEntity);
                        String key = "Encounter/" + encEntity.getId();
                        stagedResourcesByKey.put(key, enc);
                        sensitivityCandidates.add(encounterSegment(encEntity));
                    });
        }

        // 3. Patient Observations
        if (isTypeAllowed("Observation", allowedResourceTypes) && observationRepository != null) {
            observationRepository.findByFacilityIdAndPatientIdOrderByEffectiveAtDesc(facilityId, patientId).stream()
                    .filter(o -> facilityId.equals(o.getFacilityId()) && patientId.equals(o.getPatientId()))
                    .filter(o -> sinceInstant == null || o.getEffectiveAt() == null || !o.getEffectiveAt().isBefore(sinceInstant))
                    .forEach(obsEntity -> {
                        Observation obs = toFhirObservation(obsEntity);
                        String key = "Observation/" + obsEntity.getId();
                        stagedResourcesByKey.put(key, obs);
                        SensitivityCategory cat = detectSensitivityFromText(
                                (obsEntity.getCodeDisplay() != null ? obsEntity.getCodeDisplay() : "")
                                        + " " + (obsEntity.getCode() != null ? obsEntity.getCode() : ""));
                        sensitivityCandidates.add(new ClinicalSegmentItem(
                                obsEntity.getId().toString(),
                                "Observation",
                                obsEntity.getCodeDisplay() != null ? obsEntity.getCodeDisplay() : "Observation",
                                cat,
                                cat != null ? cat.defaultConfidentiality() : ConfidentialityLevel.N));
                    });
        }

        // 4. Active Patient Consent directives
        if (isTypeAllowed("Consent", allowedResourceTypes) && consentService != null) {
            for (FhirConsentDirective dir : consentService.listPatientConsents(patientId)) {
                Consent c = FHIR_R4.newJsonParser().parseResource(Consent.class, dir.fhirConsentJson());
                stagedResourcesByKey.put("Consent/" + dir.consentId(), c);
                sensitivityCandidates.add(new ClinicalSegmentItem(
                        dir.consentId().toString(), "Consent", "Privacy Consent", null, ConfidentialityLevel.N));
            }
        }

        // 5. Enforce HL7 DS4P privacy segmentation & Break-the-Glass
        int redactedCount = 0;
        boolean btgApplied = false;
        List<String> securityLabels = List.of("http://terminology.hl7.org/CodeSystem/v3-Confidentiality|N");

        if (consentService != null && !sensitivityCandidates.isEmpty()) {
            SegmentedAccessEvaluationResult eval = consentService.evaluateSegmentedAccess(
                    patientId,
                    actorId != null ? actorId : "PORTABILITY_CLIENT",
                    breakTheGlassToken != null && !breakTheGlassToken.isBlank() ? "ETREAT" : "TREAT",
                    breakTheGlassToken,
                    sensitivityCandidates
            );
            redactedCount = eval.redactedItemsCount();
            btgApplied = eval.breakTheGlassApplied();
            securityLabels = eval.appliedSecurityLabels();

            Set<String> permittedKeys = eval.permittedItems().stream()
                    .map(i -> i.resourceType() + "/" + i.itemId())
                    .collect(java.util.stream.Collectors.toSet());

            for (Map.Entry<String, Resource> entry : stagedResourcesByKey.entrySet()) {
                if (permittedKeys.contains(entry.getKey())) {
                    addBundleEntry(bundle, counts, entry.getValue(), entry.getKey());
                }
            }
        }

        bundle.setTotal(bundle.getEntry().size());
        Meta meta = new Meta().setLastUpdated(new Date());
        for (String secLabel : securityLabels) {
            String[] parts = secLabel.split("\\|", 2);
            if (parts.length == 2) {
                meta.addSecurity(new Coding().setSystem(parts[0]).setCode(parts[1]));
            }
        }
        bundle.setMeta(meta);

        String bundleJson = FHIR_R4.newJsonParser().setPrettyPrint(true).encodeResourceToString(bundle);

        if (fhirAuditLoggingService != null) {
            fhirAuditLoggingService.recordFhirAccess(new FhirAccessAuditCommand(
                    facilityId.toString(),
                    actorId != null ? actorId : "PORTABILITY_CLIENT",
                    "ROLE_CLINICIAN",
                    "FHIR_PATIENT_EVERYTHING_EXPORT",
                    "Patient",
                    patientId.toString(),
                    patientId,
                    "GET",
                    "/api/v1/fhir/Patient/" + patientId + "/$everything",
                    "127.0.0.1",
                    null,
                    "SUCCESS",
                    0L,
                    "Exported Patient/$everything bundle=" + bundleId + " resources=" + bundle.getTotal()
                            + " redacted=" + redactedCount
            ));
        }

        return new ChartEverythingExportResponse(
                bundleId,
                "Patient/$everything",
                patientId,
                patientId,
                bundle.getTotal(),
                redactedCount,
                btgApplied,
                Map.copyOf(counts),
                securityLabels,
                bundleJson,
                Instant.now()
        );
    }

    /**
     * Executes HL7 FHIR R4 {@code Encounter/{id}/$everything} returning the encounter,
     * subject patient, and linked clinical observations.
     */
    @ClinicalAudit(action = "FHIR_ENCOUNTER_EVERYTHING_EXPORT", resourceType = "Encounter")
    public ChartEverythingExportResponse exportEncounterEverything(
            UUID encounterId,
            String actorId,
            String breakTheGlassToken) {
        if (encounterId == null) {
            throw new IllegalArgumentException("encounterId is required for Encounter/$everything");
        }
        UUID facilityId = requireFacility();
        if (consentService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chart consent service unavailable");
        }
        if (actorId == null || actorId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chart export actor required");
        }
        if (encounterRepository == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Encounter repository unavailable");
        }
        var encEntity = encounterRepository.findById(encounterId)
                .filter(e -> facilityId.equals(e.getFacilityId()) && encounterId.equals(e.getId()))
                .orElseThrow(() -> new NoSuchElementException("Encounter not found for $everything: " + encounterId));

        UUID patientId = encEntity.getPatientId();
        UUID bundleId = UUID.randomUUID();
        Bundle bundle = new Bundle();
        bundle.setId(bundleId.toString());
        bundle.setType(BundleType.SEARCHSET);
        bundle.setTimestamp(new Date());

        Map<String, Integer> counts = new LinkedHashMap<>();

        Map<String, Resource> staged = new LinkedHashMap<>();
        List<ClinicalSegmentItem> candidates = new ArrayList<>();
        String encounterKey = "Encounter/" + encounterId;
        String patientKey = "Patient/" + patientId;
        staged.put(encounterKey, toFhirEncounter(encEntity));
        candidates.add(encounterSegment(encEntity));
        staged.put(patientKey, resolvePatientResource(patientId, facilityId));
        candidates.add(new ClinicalSegmentItem(patientId.toString(), "Patient",
                "Patient Demographics", null, ConfidentialityLevel.N));

        if (observationRepository != null) {
            observationRepository.findByFacilityIdAndEncounterIdOrderByEffectiveAtDesc(facilityId, encounterId).stream()
                    .filter(o -> facilityId.equals(o.getFacilityId()) && encounterId.equals(o.getEncounterId()) && patientId.equals(o.getPatientId()))
                    .forEach(o -> {
                        staged.put("Observation/" + o.getId(), toFhirObservation(o));
                        SensitivityCategory cat = detectSensitivityFromText(
                                (o.getCodeDisplay() != null ? o.getCodeDisplay() : "") + " "
                                        + (o.getCode() != null ? o.getCode() : ""));
                        candidates.add(new ClinicalSegmentItem(o.getId().toString(), "Observation",
                                "Observation", cat, cat != null ? cat.defaultConfidentiality() : ConfidentialityLevel.N));
                    });
        }

        SegmentedAccessEvaluationResult eval = consentService.evaluateSegmentedAccess(
                patientId, actorId,
                breakTheGlassToken != null && !breakTheGlassToken.isBlank() ? "ETREAT" : "TREAT",
                breakTheGlassToken, candidates);
        if (eval == null || !patientId.equals(eval.patientId()) || !actorId.trim().equals(eval.actorId())
                || eval.permittedItems() == null || eval.appliedSecurityLabels() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chart consent evaluation unavailable");
        }
        Set<String> permitted = eval.permittedItems().stream()
                .map(i -> i.resourceType() + "/" + i.itemId())
                .collect(java.util.stream.Collectors.toSet());
        if (!permitted.contains(encounterKey) || !permitted.contains(patientKey)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Encounter chart access denied");
        }
        staged.forEach((key, resource) -> {
            if (permitted.contains(key)) addBundleEntry(bundle, counts, resource, key);
        });
        Meta meta = new Meta().setLastUpdated(new Date());
        for (String label : eval.appliedSecurityLabels()) {
            String[] parts = label.split("\\|", 2);
            if (parts.length == 2) meta.addSecurity(new Coding().setSystem(parts[0]).setCode(parts[1]));
        }
        bundle.setMeta(meta);
        bundle.setTotal(bundle.getEntry().size());
        String bundleJson = FHIR_R4.newJsonParser().setPrettyPrint(true).encodeResourceToString(bundle);

        return new ChartEverythingExportResponse(
                bundleId,
                "Encounter/$everything",
                encounterId,
                patientId,
                bundle.getTotal(),
                staged.size() - bundle.getTotal(),
                eval.breakTheGlassApplied(),
                Map.copyOf(counts),
                eval.appliedSecurityLabels(),
                bundleJson,
                Instant.now()
        );
    }

    /**
     * Executes FHIR Patient Compartment search ({@code GET /api/v1/fhir/Patient/{id}/{resourceType}}).
     */
    public ChartEverythingExportResponse searchPatientCompartment(
            UUID patientId,
            String resourceType,
            String actorId,
            String breakTheGlassToken) {
        if (resourceType == null || resourceType.isBlank()) {
            throw new IllegalArgumentException("Compartment resourceType is required");
        }
        return exportPatientEverything(patientId, actorId, breakTheGlassToken, Set.of(resourceType.trim()), null);
    }

    private static UUID requireFacility() {
        return FacilityContext.getFacilityId().orElseThrow(() ->
                new ResponseStatusException(HttpStatus.FORBIDDEN, "Active facility scope required"));
    }

    private Patient resolvePatientResource(UUID patientId, UUID facilityId) {
        if (patientService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Patient service unavailable");
        }
        var criteria = new PatientService.PatientSearchCriteria(
                patientId, facilityId, null, null, null, null, null, null, null, null, null, 0, 1);
        Bundle matches = patientService.searchFhirBundle(criteria);
        if (matches == null || matches.getTotal() != 1 || matches.getEntry().size() != 1
                || !(matches.getEntryFirstRep().getResource() instanceof Patient patient)
                || !patientId.toString().equals(patient.getIdElement().getIdPart())) {
            throw new NoSuchElementException("Patient not found in active facility");
        }
        return patient;
    }

    // The encounter entity has no chief complaint; that field belongs to triage evidence.
    private static ClinicalSegmentItem encounterSegment(EncounterEntity entity) {
        SensitivityCategory cat = detectSensitivityFromText(entity.getPrimaryIcd10());
        return new ClinicalSegmentItem(entity.getId().toString(), "Encounter", "Encounter",
                cat, cat != null ? cat.defaultConfidentiality() : ConfidentialityLevel.N);
    }

    static Encounter toFhirEncounter(EncounterEntity entity) {
        if (entity.getStatus() == null || entity.getStatus().isBlank()
                || entity.getEncounterClass() == null || entity.getEncounterClass().isBlank()) {
            throw new IllegalArgumentException("Encounter status and class are required for chart export");
        }
        Encounter.EncounterStatus status = switch (entity.getStatus().trim().toUpperCase(Locale.ROOT).replace('-', '_')) {
            case "PLANNED" -> Encounter.EncounterStatus.PLANNED;
            case "ARRIVED" -> Encounter.EncounterStatus.ARRIVED;
            case "TRIAGED" -> Encounter.EncounterStatus.TRIAGED;
            case "IN_PROGRESS", "INPROGRESS" -> Encounter.EncounterStatus.INPROGRESS;
            case "ONLEAVE", "ON_LEAVE" -> Encounter.EncounterStatus.ONLEAVE;
            case "FINISHED", "COMPLETED", "DISCHARGED" -> Encounter.EncounterStatus.FINISHED;
            case "CANCELLED" -> Encounter.EncounterStatus.CANCELLED;
            case "ENTERED_IN_ERROR", "ENTEREDINERROR" -> Encounter.EncounterStatus.ENTEREDINERROR;
            case "UNKNOWN" -> Encounter.EncounterStatus.UNKNOWN;
            default -> throw new IllegalArgumentException("Unsupported encounter status for chart export");
        };
        Encounter enc = new Encounter();
        enc.setId(entity.getId().toString());
        enc.setSubject(new Reference("Patient/" + entity.getPatientId()));
        enc.setStatus(status);
        enc.setClass_(new Coding().setSystem("http://terminology.hl7.org/CodeSystem/v3-ActCode")
                .setCode(entity.getEncounterClass()));
        if (entity.getStartedAt() != null) enc.getPeriod().setStart(Date.from(entity.getStartedAt()));
        if (entity.getEndedAt() != null) enc.getPeriod().setEnd(Date.from(entity.getEndedAt()));
        return enc;
    }

    static Observation toFhirObservation(ObservationEntity entity) {
        Observation obs = new Observation();
        obs.setId(entity.getId().toString());
        if (entity.getStatus() == null || entity.getStatus().isBlank()) {
            throw new IllegalArgumentException("Observation status is required for chart export");
        }
        obs.setStatus(Observation.ObservationStatus.fromCode(entity.getStatus()));
        if (!obs.hasStatus()) {
            throw new IllegalArgumentException("Invalid observation status for chart export");
        }
        obs.setSubject(new Reference("Patient/" + entity.getPatientId()));
        if (entity.getEncounterId() != null) {
            obs.setEncounter(new Reference("Encounter/" + entity.getEncounterId()));
        }
        if (entity.getCode() == null || entity.getCode().isBlank()) {
            throw new IllegalArgumentException("Observation code is required for chart export");
        }
        Coding coding = new Coding().setCode(entity.getCode());
        if (entity.getCodeSystem() != null && !entity.getCodeSystem().isBlank()) {
            coding.setSystem(entity.getCodeSystem());
        }
        if (entity.getCodeDisplay() != null && !entity.getCodeDisplay().isBlank()) {
            coding.setDisplay(entity.getCodeDisplay());
        }
        CodeableConcept concept = new CodeableConcept().addCoding(coding);
        if (entity.getCodeText() != null && !entity.getCodeText().isBlank()) {
            concept.setText(entity.getCodeText());
        }
        obs.setCode(concept);
        return obs;
    }

    private static void addBundleEntry(Bundle bundle, Map<String, Integer> counts, Resource resource, String fullUrl) {
        bundle.addEntry().setFullUrl(fullUrl).setResource(resource);
        String typeName = resource.fhirType();
        counts.merge(typeName, 1, Integer::sum);
    }

    private static boolean isTypeAllowed(String resourceType, Set<String> allowedTypes) {
        if (allowedTypes == null || allowedTypes.isEmpty()) {
            return true;
        }
        return allowedTypes.stream().anyMatch(t -> t.equalsIgnoreCase(resourceType));
    }

    private static SensitivityCategory detectSensitivityFromText(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("hiv") || lower.contains("antiretroviral") || lower.contains("b20")) {
            return SensitivityCategory.HIV;
        }
        if (lower.contains("psych") || lower.contains("bipolar") || lower.contains("schizophren") || lower.contains("depress")) {
            return SensitivityCategory.PSY;
        }
        if (lower.contains("substance") || lower.contains("opioid") || lower.contains("addiction")) {
            return SensitivityCategory.ETH;
        }
        return null;
    }
}
