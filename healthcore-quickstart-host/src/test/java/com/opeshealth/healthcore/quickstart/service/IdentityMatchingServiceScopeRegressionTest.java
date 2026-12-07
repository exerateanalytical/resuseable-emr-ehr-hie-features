package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.service.PatientService;
import com.opeshealth.healthcore.service.PatientService.PatientSearchCriteria;
import com.opeshealth.healthcore.service.PatientService.PatientSearchResult;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class IdentityMatchingServiceScopeRegressionTest {
    private static final UUID A = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private PatientService patients;
    private IdentityMatchingService matcher;

    @BeforeEach
    void setup() {
        FacilityContext.clear();
        patients = mock(PatientService.class);
        matcher = new IdentityMatchingService(patients);
    }

    @AfterEach
    void clear() {
        FacilityContext.clear();
    }

    @Test
    void absentScopeCannotSearchThroughEitherServiceEntryPoint() {
        denied(() -> matcher.evaluatePatientMatch(A, new Patient(), false, 10, false, null));
        denied(() -> matcher.evaluateEntityMatch(A, probe(A), false, 10, false, null));
        verifyNoInteractions(patients);
    }

    @Test
    void missingOrForgedRequestedFacilityCannotSearch() {
        FacilityContext.setFacilityId(A);
        denied(() -> matcher.evaluatePatientMatch(null, new Patient(), false, 10, false, null));
        denied(() -> matcher.evaluatePatientMatch(B, new Patient(), false, 10, false, null));
        denied(() -> matcher.evaluateEntityMatch(null, probe(A), false, 10, false, null));
        denied(() -> matcher.evaluateEntityMatch(B, probe(B), false, 10, false, null));
        verifyNoInteractions(patients);
    }

    @Test
    void foreignOrUnscopedProbeCannotSearch() {
        FacilityContext.setFacilityId(A);
        denied(() -> matcher.evaluateEntityMatch(A, probe(B), false, 10, true, null));
        denied(() -> matcher.evaluateEntityMatch(A, probe(null), false, 10, true, null));
        verifyNoInteractions(patients);
    }

    @Test
    void scopedFhirMatchUsesOnlyScopedSearchCriteria() {
        FacilityContext.setFacilityId(A);
        when(patients.searchPatients(any())).thenReturn(new PatientSearchResult(List.of(), 0, 0, 500));
        var result = matcher.evaluatePatientMatch(A, new Patient(), false, 10, false, null);
        assertEquals(A, result.facilityId());
        assertEquals(0, result.totalCandidatesEvaluated());
        var criteria = org.mockito.ArgumentCaptor.forClass(PatientSearchCriteria.class);
        verify(patients).searchPatients(criteria.capture());
        assertEquals(A, criteria.getValue().facilityId());
    }

    @Test
    void foreignReturnedCandidateFailsClosedBeforeMatching() {
        FacilityContext.setFacilityId(A);
        when(patients.searchPatients(any())).thenReturn(
                new PatientSearchResult(List.of(probe(A), probe(B)), 2, 0, 500));
        denied(() -> matcher.evaluateEntityMatch(A, probe(A), false, 10, true, null));
        verify(patients).searchPatients(any());
        verifyNoMoreInteractions(patients);
    }

    @Test
    void duplicateScanRequiresExplicitMatchingScopeAndRejectsCrossFacilityMode() {
        denied(() -> matcher.scanDatabaseForDuplicates(A, false, null, null));
        FacilityContext.setFacilityId(A);
        denied(() -> matcher.scanDatabaseForDuplicates(null, false, null, null));
        denied(() -> matcher.scanDatabaseForDuplicates(B, false, null, null));
        denied(() -> matcher.scanDatabaseForDuplicates(A, true, null, null));
        verifyNoInteractions(patients);
    }

    @Test
    void duplicateScanRejectsForeignPoolBeforeFlagging() {
        FacilityContext.setFacilityId(A);
        when(patients.searchPatients(any())).thenReturn(
                new PatientSearchResult(List.of(probe(A), probe(B)), 2, 0, 500));
        denied(() -> matcher.scanDatabaseForDuplicates(A, false, 0.40, null));
        assertTrue(matcher.listDuplicateFlags(A, null).isEmpty());
        verify(patients).searchPatients(any());
        verifyNoMoreInteractions(patients);
    }

    @Test
    void duplicateScanUsesScopedSearchAndFlagListingRejectsMissingOrForeignScope() {
        denied(() -> matcher.listDuplicateFlags(A, null));
        FacilityContext.setFacilityId(A);
        denied(() -> matcher.listDuplicateFlags(null, null));
        denied(() -> matcher.listDuplicateFlags(B, null));
        when(patients.searchPatients(any())).thenReturn(new PatientSearchResult(List.of(), 0, 0, 500));
        var result = matcher.scanDatabaseForDuplicates(A, false, null, null);
        assertEquals(A, result.facilityId());
        assertFalse(result.crossFacilityScan());
        assertEquals(0, result.totalPendingManualResolution());
        var criteria = org.mockito.ArgumentCaptor.forClass(PatientSearchCriteria.class);
        verify(patients).searchPatients(criteria.capture());
        assertEquals(A, criteria.getValue().facilityId());
    }

    @Test
    void foreignFlagCannotBeReadResolvedOrCounted() {
        FacilityContext.setFacilityId(A);
        var left = probe(A);
        var right = probe(A);
        left.setActive(true);
        right.setActive(true);
        when(patients.searchPatients(any())).thenReturn(
                new PatientSearchResult(List.of(left, right), 2, 0, 500));
        var scan = matcher.scanDatabaseForDuplicates(A, false, 0.40, null);
        assertEquals(1, scan.flaggedPairs().size());
        UUID flagId = scan.flaggedPairs().get(0).flagId();
        assertEquals(flagId, matcher.getDuplicateFlag(flagId).flagId());

        FacilityContext.clear();
        denied(() -> matcher.getDuplicateFlag(flagId));
        FacilityContext.setFacilityId(B);
        assertThrows(java.util.NoSuchElementException.class, () -> matcher.getDuplicateFlag(flagId));
        var request = new IdentityMatchingService.ManualResolutionRequest(
                IdentityMatchingService.ManualResolutionAction.CONFIRM_DUPLICATE_AND_MERGE,
                left.getId(), "synthetic-steward", "synthetic");
        assertThrows(java.util.NoSuchElementException.class,
                () -> matcher.resolveDuplicateFlag(flagId, request, null));
        when(patients.searchPatients(any())).thenReturn(new PatientSearchResult(List.of(), 0, 0, 500));
        assertTrue(matcher.listDuplicateFlags(B, null).isEmpty());
        assertEquals(0, matcher.scanDatabaseForDuplicates(B, false, null, null).totalPendingManualResolution());
        FacilityContext.setFacilityId(A);
        assertEquals(IdentityMatchingService.DuplicateFlagStatus.PENDING_MANUAL_RESOLUTION,
                matcher.getDuplicateFlag(flagId).status());
        verify(patients, times(2)).searchPatients(any());
        verifyNoMoreInteractions(patients);
    }

    private static PatientAggregateEntity probe(UUID facility) {
        var probe = new PatientAggregateEntity();
        probe.setId(UUID.randomUUID());
        probe.setFacilityId(facility);
        probe.setFamilyName("Synthetic");
        probe.setGivenName("Patient");
        return probe;
    }

    private static void denied(org.junit.jupiter.api.function.Executable action) {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class, action).getStatusCode());
    }
}
