package com.opeshealth.healthcore.quickstart.web;

import com.opeshealth.healthcore.quickstart.service.*;
import com.opeshealth.healthcore.service.PatientService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.hl7.fhir.r4.model.Bundle;
import org.junit.jupiter.api.*;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class FhirCrudFacilityScopeRegressionTest {
    private static final UUID ACTIVE = new UUID(0, 101);
    private static final UUID FOREIGN = new UUID(0, 102);
    private final PatientService patient = mock(PatientService.class);
    private final PatientController patientController = new PatientController(patient);
    private final ObservationService observation = mock(ObservationService.class);
    private final ObservationController observationController = new ObservationController(observation);
    private final EncounterService encounter = mock(EncounterService.class);
    private final EncounterController encounterController = new EncounterController(encounter);
    private final PractitionerService practitioner = mock(PractitionerService.class);
    private final PractitionerController practitionerController = new PractitionerController(practitioner);
    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private void searches(UUID query, UUID header) {
        assertThrows(AccessDeniedException.class, () -> patientController.searchPatients(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0));
        assertThrows(AccessDeniedException.class, () -> observationController.searchObservations(null, null, null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0));
        assertThrows(AccessDeniedException.class, () -> encounterController.searchEncounters(null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0));
        assertThrows(AccessDeniedException.class, () -> practitionerController.searchPractitioners(null, null, null, null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0));
    }

    private void creates(UUID query, UUID header) {
        assertThrows(AccessDeniedException.class, () -> patientController.createPatient(query, header, "{}"));
        assertThrows(AccessDeniedException.class, () -> observationController.createObservation(query, header, "{}"));
        assertThrows(AccessDeniedException.class, () -> encounterController.createEncounter(query, header, "{}"));
        assertThrows(AccessDeniedException.class, () -> practitionerController.createPractitioner(query, header, "{}"));
    }

    @Test void missingContextCannotBeSuppliedByCaller() {
        for (UUID query : new UUID[]{null, ACTIVE}) {
            for (UUID header : new UUID[]{null, ACTIVE}) {
                searches(query, header);
                creates(query, header);
            }
        }
        verifyNoInteractions(patient, observation, encounter, practitioner);
    }

    @Test void conflictingInputsRejectBeforeAnyServiceCall() {
        FacilityContext.setFacilityId(ACTIVE);
        for (UUID[] pair : new UUID[][]{{FOREIGN, null}, {null, FOREIGN}, {ACTIVE, FOREIGN}, {FOREIGN, ACTIVE}}) {
            searches(pair[0], pair[1]);
            creates(pair[0], pair[1]);
        }
        verifyNoInteractions(patient, observation, encounter, practitioner);
    }

    @Test void validSearchesForwardOnlyActiveInstitution() {
        FacilityContext.setFacilityId(ACTIVE);
        Bundle bundle = new Bundle();
        when(patient.searchFhirBundle(any(PatientService.PatientSearchCriteria.class))).thenReturn(bundle);
        when(patient.encodeFhirResource(bundle)).thenReturn("{}");
        when(observation.searchFhirBundle(any(ObservationService.ObservationSearchCriteria.class))).thenReturn(bundle);
        when(observation.encodeFhirResource(bundle)).thenReturn("{}");
        when(encounter.searchFhirBundle(any(EncounterService.EncounterSearchCriteria.class))).thenReturn(bundle);
        when(encounter.encodeFhirResource(bundle)).thenReturn("{}");
        when(practitioner.searchFhirBundle(any(PractitionerService.PractitionerSearchCriteria.class))).thenReturn(bundle);
        when(practitioner.encodeFhirResource(bundle)).thenReturn("{}");
        for (UUID query : new UUID[]{null, ACTIVE}) {
            for (UUID header : new UUID[]{null, ACTIVE}) {
                assertEquals("{}", patientController.searchPatients(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0).getBody());
                assertEquals("{}", observationController.searchObservations(null, null, null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0).getBody());
                assertEquals("{}", encounterController.searchEncounters(null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0).getBody());
                assertEquals("{}", practitionerController.searchPractitioners(null, null, null, null, null, null, null, null, null, null, null, null, null, null, query, header, 20, 0).getBody());
            }
        }
        verify(patient, times(4)).searchFhirBundle(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(patient, times(4)).encodeFhirResource(bundle);
        verify(observation, times(4)).searchFhirBundle(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(observation, times(4)).encodeFhirResource(bundle);
        verify(encounter, times(4)).searchFhirBundle(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(encounter, times(4)).encodeFhirResource(bundle);
        verify(practitioner, times(4)).searchFhirBundle(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(practitioner, times(4)).encodeFhirResource(bundle);
    }

    @Test void missingScopeRejectsCdsRelatedReadAndUpdateBeforeSideEffects() {
        assertThrows(AccessDeniedException.class, () -> patientController.getPatientById(ACTIVE));
        assertThrows(AccessDeniedException.class, () -> observationController.updateObservation(ACTIVE, null, "{}"));
        verifyNoInteractions(patient, observation);
    }
}
