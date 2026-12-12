package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.emr.domain.EmrEntities.EncounterEntity;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.service.PatientService;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BulkExportScopeRegressionTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private final PatientService patients = mock(PatientService.class);
    private final PractitionerService practitioners = mock(PractitionerService.class);
    private final EncounterService encounters = mock(EncounterService.class);
    private final ObservationService observations = mock(ObservationService.class);
    private final FhirBulkDataExportService service =
            new FhirBulkDataExportService(patients, practitioners, encounters, observations);

    @AfterEach
    void clear() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    private void scope(UUID id, String actor) {
        FacilityContext.setFacilityId(id);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, "synthetic", List.of()));
    }

    private FhirBulkDataExportService.BulkExportRequest request(UUID id, String actor) {
        return new FhirBulkDataExportService.BulkExportRequest(id, null, List.of(patientId),
                List.of("Patient"), null, "ndjson", actor, "/synthetic");
    }

    private void emptyClinicalPages() {
        when(encounters.searchEncounters(any())).thenReturn(
                new EncounterService.EncounterSearchResult(List.of(), 0, 0, 100));
        when(observations.searchObservations(any())).thenReturn(
                new ObservationService.ObservationSearchResult(List.of(), 0, 0, 100));
    }

    @Test
    void requiresFacilityAndAuthenticatedMatchingActorBeforeReading() {
        assertThrows(ResponseStatusException.class, () -> service.initiateCohortExport(request(facility, "actor-a")));
        FacilityContext.setFacilityId(facility);
        assertThrows(ResponseStatusException.class, () -> service.initiateCohortExport(request(facility, "actor-a")));
        scope(facility, "actor-a");
        assertThrows(ResponseStatusException.class, () -> service.initiateCohortExport(request(facility, "actor-b")));
        assertThrows(ResponseStatusException.class, () -> service.initiateCohortExport(request(UUID.randomUUID(), "actor-a")));
        verifyNoInteractions(patients, practitioners, encounters, observations);
    }

    @Test
    void jobAccessAndDeletionAreBoundToFacilityAndActor() {
        scope(facility, "actor-a");
        emptyClinicalPages();
        var bundle = new Bundle().setTotal(1);
        var patient = new Patient();
        patient.setId(patientId.toString());
        bundle.addEntry().setResource(patient);
        when(patients.searchFhirBundle(any())).thenAnswer(call -> {
            PatientService.PatientSearchCriteria criteria = call.getArgument(0);
            assertEquals(facility, criteria.facilityId());
            assertEquals(patientId, criteria.id());
            return bundle;
        });
        var job = service.initiateCohortExport(request(facility, "actor-a"));
        assertEquals(1, service.getExportJobManifest(job.jobId(), null).totalExportedResources());
        scope(UUID.randomUUID(), "actor-a");
        assertThrows(NoSuchElementException.class, () -> service.getExportJobManifest(job.jobId(), null));
        assertThrows(NoSuchElementException.class, () -> service.downloadNdjsonFile(job.jobId(), "Patient"));
        assertThrows(NoSuchElementException.class, () -> service.exportJobAsFhirBundle(job.jobId()));
        assertThrows(NoSuchElementException.class, () -> service.deleteExportJob(job.jobId()));
        scope(facility, "actor-b");
        assertThrows(NoSuchElementException.class, () -> service.downloadNdjsonFile(job.jobId(), "Patient"));
        assertThrows(NoSuchElementException.class, () -> service.deleteExportJob(job.jobId()));
        scope(facility, "actor-a");
        assertTrue(service.downloadNdjsonFile(job.jobId(), "Patient").contains(patientId.toString()));
        service.deleteExportJob(job.jobId());
        assertThrows(NoSuchElementException.class, () -> service.getExportJobManifest(job.jobId(), null));
    }

    @Test
    void rejectsUnexpectedPatientIdentity() {
        scope(facility, "actor-a");
        emptyClinicalPages();
        var bundle = new Bundle().setTotal(1);
        var patient = new Patient();
        patient.setId(UUID.randomUUID().toString());
        bundle.addEntry().setResource(patient);
        when(patients.searchFhirBundle(any())).thenReturn(bundle);
        assertThrows(NoSuchElementException.class, () -> service.initiateCohortExport(request(facility, "actor-a")));
    }

    @Test
    void rejectsIncompleteEncounterPageRatherThanClaimingCompleteExport() {
        scope(facility, "actor-a");
        when(encounters.searchEncounters(any())).thenReturn(
                new EncounterService.EncounterSearchResult(List.of(), 101, 0, 100));
        assertThrows(IllegalStateException.class, () -> service.initiateCohortExport(request(facility, "actor-a")));
        verifyNoInteractions(patients, observations);
    }

    @Test
    void resolvesOnlyCanonicalAttendingPractitionerReferences() {
        UUID practitioner = UUID.randomUUID();
        var encounter = new EncounterEntity();
        encounter.setAttendingId(practitioner.toString());
        assertEquals(practitioner, FhirBulkDataExportService.attendingPractitionerId(encounter));
        encounter.setAttendingId("Practitioner/" + practitioner);
        assertEquals(practitioner, FhirBulkDataExportService.attendingPractitionerId(encounter));
        encounter.setAttendingId("Organization/" + practitioner);
        assertNull(FhirBulkDataExportService.attendingPractitionerId(encounter));
    }
}
