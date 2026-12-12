package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.emr.domain.EmrEntities.EncounterEntity;
import com.opeshealth.healthcore.quickstart.domain.EncounterRepository;
import com.opeshealth.healthcore.quickstart.domain.ObservationRepository;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.ClinicalSegmentItem;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.SegmentedAccessEvaluationResult;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.SensitivityCategory;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.service.PatientService;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EncounterChartEvidenceRegressionTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();

    @AfterEach
    void clear() {
        FacilityContext.clear();
    }

    private EncounterEntity encounter() {
        var e = new EncounterEntity();
        e.setFacilityId(facility);
        e.setPatientId(patientId);
        e.setEncounterClass("EMER");
        e.setStatus("IN_PROGRESS");
        e.setStartedAt(Instant.parse("2026-01-01T10:00:00Z"));
        return e;
    }

    @Test
    void preservesEncounterStatusClassAndPeriodRatherThanInventingFinished() {
        var e = encounter();
        var result = FhirChartPortabilityService.toFhirEncounter(e);
        assertEquals(Encounter.EncounterStatus.INPROGRESS, result.getStatus());
        assertEquals("EMER", result.getClass_().getCode());
        assertEquals(e.getStartedAt(), result.getPeriod().getStart().toInstant());
        assertFalse(result.getPeriod().hasEnd());
        e.setStatus("ENTERED_IN_ERROR");
        assertEquals(Encounter.EncounterStatus.ENTEREDINERROR,
                FhirChartPortabilityService.toFhirEncounter(e).getStatus());
    }

    @Test
    void rejectsAbsentClassAndUnrecognizedStatus() {
        var e = encounter();
        e.setEncounterClass(null);
        assertThrows(IllegalArgumentException.class, () -> FhirChartPortabilityService.toFhirEncounter(e));
        e.setEncounterClass("EMER");
        e.setStatus("SYNTHETIC_INVALID");
        assertThrows(IllegalArgumentException.class, () -> FhirChartPortabilityService.toFhirEncounter(e));
    }

    @Test
    void missingConsentProviderDeniesEncounterBeforeDataAccess() {
        FacilityContext.setFacilityId(facility);
        var patients = mock(PatientService.class);
        var encounters = mock(EncounterRepository.class);
        var observations = mock(ObservationRepository.class);
        var service = new FhirChartPortabilityService(patients, encounters, observations, null, null);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> service.exportEncounterEverything(UUID.randomUUID(), "synthetic", null)).getStatusCode());
        verifyNoInteractions(patients, encounters, observations);
    }

    @Test
    void deniedSensitiveEncounterCannotBeExported() {
        FacilityContext.setFacilityId(facility);
        var e = encounter();
        e.setPrimaryIcd10("B20");
        var patients = mock(PatientService.class);
        var encounters = mock(EncounterRepository.class);
        var consent = mock(ConsentService.class);
        when(encounters.findById(e.getId())).thenReturn(Optional.of(e));
        var bundle = new Bundle().setTotal(1);
        var patient = new Patient();
        patient.setId(patientId.toString());
        bundle.addEntry().setResource(patient);
        when(patients.searchFhirBundle(any())).thenReturn(bundle);
        when(consent.evaluateSegmentedAccess(eq(patientId), eq("synthetic"), eq("TREAT"), isNull(), anyList()))
                .thenAnswer(invocation -> {
                    List<ClinicalSegmentItem> items = invocation.getArgument(4);
                    assertEquals(SensitivityCategory.HIV, items.get(0).sensitivityCategory());
                    return new SegmentedAccessEvaluationResult(patientId, "synthetic", "TREAT", false,
                            null, 2, 1, 1, List.of(items.get(1)), List.of("redacted"), List.of());
                });
        var service = new FhirChartPortabilityService(patients, encounters, null, consent, null);
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.exportEncounterEverything(e.getId(), "synthetic", null)).getStatusCode());
    }

    @Test
    void presentedTokenIsNotReportedAsAppliedWithoutConsentEvaluation() {
        FacilityContext.setFacilityId(facility);
        var e = encounter();
        var patients = mock(PatientService.class);
        var encounters = mock(EncounterRepository.class);
        var consent = mock(ConsentService.class);
        when(encounters.findById(e.getId())).thenReturn(Optional.of(e));
        var bundle = new Bundle().setTotal(1);
        var patient = new Patient();
        patient.setId(patientId.toString());
        bundle.addEntry().setResource(patient);
        when(patients.searchFhirBundle(any())).thenReturn(bundle);
        when(consent.evaluateSegmentedAccess(eq(patientId), eq("synthetic"), eq("ETREAT"),
                eq("synthetic-invalid-token"), anyList())).thenAnswer(invocation -> {
                    List<ClinicalSegmentItem> items = invocation.getArgument(4);
                    return new SegmentedAccessEvaluationResult(patientId, "synthetic", "ETREAT", false,
                            null, 2, 2, 0, items, List.of(), List.of());
                });
        var service = new FhirChartPortabilityService(patients, encounters, null, consent, null);
        var result = service.exportEncounterEverything(e.getId(), "synthetic", "synthetic-invalid-token");
        assertFalse(result.breakTheGlassApplied());
        assertEquals(2, result.totalResourcesExported());
    }
}
