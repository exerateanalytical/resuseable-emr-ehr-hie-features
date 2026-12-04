package com.opeshealth.healthcore.mpi.fhir;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.service.MpiCommandService;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FhirPatientFacilityTest {

    private final PatientRepository patients = mock(PatientRepository.class);
    private final FhirPatientController controller = new FhirPatientController(mock(MpiCommandService.class), patients);

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void requiresFacilityBeforeReadingOrUpdating() {
        UUID patientId = UUID.randomUUID();
        assertThrows(AccessDeniedException.class, () -> controller.readFhirPatient(patientId));
        assertThrows(AccessDeniedException.class, () -> controller.updateFhirPatient(patientId, null, "{}"));
        verifyNoInteractions(patients);
    }

    @Test
    void deniesForeignRecordAndScopesSurvivorLookup() {
        UUID facilityId = UUID.randomUUID();
        UUID foreignPatientId = UUID.randomUUID();
        FacilityContext.setFacilityId(facilityId);
        assertEquals(HttpStatus.NOT_FOUND, controller.readFhirPatient(foreignPatientId).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, controller.updateFhirPatient(foreignPatientId, null, "{}").getStatusCode());

        PatientAggregateEntity legacy = new PatientAggregateEntity();
        legacy.setFacilityId(facilityId);
        legacy.setMrn("SYNTHETIC-001");
        legacy.setGoldenRecord(false);
        legacy.setSurvivingPatientId(foreignPatientId);
        when(patients.findByIdAndFacilityId(legacy.getId(), facilityId)).thenReturn(Optional.of(legacy));
        assertEquals(HttpStatus.OK, controller.readFhirPatient(legacy.getId()).getStatusCode());

        verify(patients, never()).findById(any());
        verify(patients, never()).save(any());
    }
}
