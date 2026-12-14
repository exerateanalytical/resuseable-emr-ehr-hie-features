package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.fhir.FhirPatientController;
import com.opeshealth.healthcore.mpi.service.MpiCommandService;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientIdentifierRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientDemographicsRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FhirPatientRestUpdateFacilityScopeRegressionTest {
    private static final UUID ACTIVE = new UUID(0, 201);
    private static final UUID FOREIGN = new UUID(0, 202);
    private static final UUID PATIENT = new UUID(0, 203);
    private static final String UPDATE = "{\"resourceType\":\"Patient\",\"active\":false}";
    private final MpiCommandService mpi = mock(MpiCommandService.class);
    private final PatientRepository repo = mock(PatientRepository.class);
    private final PatientIdentifierRepository identifiers = mock(PatientIdentifierRepository.class);
    private final PatientDemographicsRepository demographics = mock(PatientDemographicsRepository.class);
    private final FhirPatientController controller =
            new FhirPatientController(mpi, repo, identifiers, demographics);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    @Test void missingTrustedFacilityDeniesBeforeRepositoryOrParsing() {
        assertEquals(403, controller.updateFhirPatient(PATIENT, null, "invalid JSON").getStatusCode().value());
        verifyNoInteractions(mpi, repo, identifiers, demographics);
    }

    @Test void absentForeignAndWrongIdResultsCannotBeMutated() {
        FacilityContext.setFacilityId(ACTIVE);
        var foreign = patient(PATIENT, FOREIGN);
        var wrongId = patient(new UUID(0, 204), ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(
                Optional.empty(), Optional.of(foreign), Optional.of(wrongId));
        for (int i = 0; i < 3; i++) {
            assertEquals(404, controller.updateFhirPatient(PATIENT, null, UPDATE).getStatusCode().value());
        }
        assertTrue(foreign.isActive());
        assertTrue(wrongId.isActive());
        verify(repo, times(3)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(mpi, identifiers, demographics);
    }

    @Test void authorizedButStaleVersionStillRejectsBeforeMutation() {
        FacilityContext.setFacilityId(ACTIVE);
        var local = patient(PATIENT, ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(local));
        assertEquals(412, controller.updateFhirPatient(PATIENT,
                Long.toString(local.getVersion() + 1), UPDATE).getStatusCode().value());
        assertTrue(local.isActive());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(mpi, identifiers, demographics);
    }

    @Test void localUpdateUsesExactAuthorizedAggregateAndPreservesVersionHeader() {
        FacilityContext.setFacilityId(ACTIVE);
        var local = patient(PATIENT, ACTIVE);
        var localController = new FhirPatientController(mpi, repo);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(local));
        when(repo.save(local)).thenReturn(local);
        var response = localController.updateFhirPatient(PATIENT,
                Long.toString(local.getVersion()), UPDATE);
        assertEquals(200, response.getStatusCode().value());
        assertFalse(local.isActive());
        assertEquals("W/\"" + local.getVersion() + "\"", response.getHeaders().getETag());
        assertEquals(ACTIVE, local.getFacilityId());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo).save(same(local));
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(mpi);
    }

    private static PatientAggregateEntity patient(UUID id, UUID facility) {
        var patient = new PatientAggregateEntity();
        patient.setId(id);
        patient.setFacilityId(facility);
        patient.setGoldenRecord(true);
        patient.setActive(true);
        patient.setMrn("SYN-" + id);
        patient.setFamilyName("Synthetic");
        patient.setGivenName("Patient");
        return patient;
    }
}
