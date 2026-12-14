package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.emr.domain.EmrEntities.EncounterEntity;
import com.opeshealth.healthcore.quickstart.domain.EncounterRepository;
import com.opeshealth.healthcore.quickstart.domain.ObservationRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.service.PatientService;
import com.opeshealth.healthcore.service.PatientService.PatientSearchCriteria;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChartPortabilityScopeRegressionTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private PatientService patients;
    private EncounterRepository encounters;
    private ObservationRepository observations;
    private ConsentService consents;
    private FhirChartPortabilityService service;

    @BeforeEach
    void setup() {
        FacilityContext.clear();
        patients = mock(PatientService.class);
        encounters = mock(EncounterRepository.class);
        observations = mock(ObservationRepository.class);
        consents = mock(ConsentService.class);
        service = new FhirChartPortabilityService(patients, encounters, observations, consents, null);
    }

    @AfterEach
    void clear() {
        FacilityContext.clear();
    }

    @Test
    void missingFacilityDeniesBothExportsBeforeDataAccess() {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> exportPatient()).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> service.exportEncounterEverything(UUID.randomUUID(), "synthetic", null)).getStatusCode());
        verifyNoInteractions(patients, encounters, observations, consents);
    }

    @Test
    void absentConsentProviderDeniesPatientExportBeforeDataAccess() {
        FacilityContext.setFacilityId(facility);
        var unavailable = new FhirChartPortabilityService(patients, encounters, observations, null, null);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> unavailable.exportPatientEverything(patientId, "synthetic", null, Set.of("Patient"), null))
                .getStatusCode());
        verifyNoInteractions(patients, encounters, observations);
    }

    @Test
    void absentPatientCannotBeFabricatedAndSearchIsFacilityScoped() {
        FacilityContext.setFacilityId(facility);
        when(patients.searchFhirBundle(any())).thenReturn(new Bundle().setTotal(0));
        assertThrows(NoSuchElementException.class, this::exportPatient);
        var captured = ArgumentCaptor.forClass(PatientSearchCriteria.class);
        verify(patients).searchFhirBundle(captured.capture());
        assertEquals(facility, captured.getValue().facilityId());
        assertEquals(patientId, captured.getValue().id());
        verifyNoInteractions(encounters, observations, consents);
    }

    @Test
    void patientAliasOrUnexpectedIdentityCannotBeExportedUnderRequestedId() {
        FacilityContext.setFacilityId(facility);
        var other = new Patient();
        other.setId(UUID.randomUUID().toString());
        var result = new Bundle().setTotal(1);
        result.addEntry().setResource(other);
        when(patients.searchFhirBundle(any())).thenReturn(result);
        assertThrows(NoSuchElementException.class, this::exportPatient);
        verifyNoInteractions(encounters, observations, consents);
    }

    @Test
    void patientStoreFailureCannotBeConvertedIntoSyntheticPatient() {
        FacilityContext.setFacilityId(facility);
        var failure = new IllegalStateException("synthetic store unavailable");
        when(patients.searchFhirBundle(any())).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class, this::exportPatient));
        verifyNoInteractions(encounters, observations, consents);
    }

    @Test
    void foreignEncounterCannotBeExported() {
        FacilityContext.setFacilityId(facility);
        var foreign = new EncounterEntity();
        foreign.setFacilityId(UUID.randomUUID());
        foreign.setPatientId(patientId);
        when(encounters.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        assertThrows(NoSuchElementException.class,
                () -> service.exportEncounterEverything(foreign.getId(), "synthetic", null));
        verifyNoInteractions(patients, observations, consents);
    }

    private void exportPatient() {
        service.exportPatientEverything(patientId, "synthetic", null, Set.of("Patient"), null);
    }
}
