package com.opeshealth.healthcore.quickstart;

import ca.uhn.fhir.context.FhirContext;
import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.fhir.FhirPatientController;
import com.opeshealth.healthcore.mpi.service.MpiCommandService;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientIdentifierRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientDemographicsRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FhirPatientRestReadFacilityScopeRegressionTest {
    private static final UUID ACTIVE = new UUID(0, 301);
    private static final UUID FOREIGN = new UUID(0, 302);
    private static final UUID PATIENT = new UUID(0, 303);
    private static final UUID SURVIVOR = new UUID(0, 304);
    private final MpiCommandService mpi = mock(MpiCommandService.class);
    private final PatientRepository repo = mock(PatientRepository.class);
    private final PatientIdentifierRepository identifiers = mock(PatientIdentifierRepository.class);
    private final PatientDemographicsRepository demographics = mock(PatientDemographicsRepository.class);
    private final FhirPatientController controller = new FhirPatientController(mpi, repo, identifiers, demographics);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    @Test void missingFacilityDeniesWithoutAnyRepositoryAccess() {
        assertEquals(403, controller.readFhirPatient(PATIENT).getStatusCode().value());
        verifyNoInteractions(mpi, repo, identifiers, demographics);
    }

    @Test void absentForeignAndWrongIdCannotBeHydrated() {
        FacilityContext.setFacilityId(ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(
                Optional.empty(), Optional.of(patient(PATIENT, FOREIGN)), Optional.of(patient(SURVIVOR, ACTIVE)));
        for (int i = 0; i < 3; i++) {
            var response = controller.readFhirPatient(PATIENT);
            assertEquals(404, response.getStatusCode().value());
            assertNull(response.getBody());
        }
        verify(repo, times(3)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(mpi, identifiers, demographics);
    }

    @Test void missingForeignAndWrongIdSurvivorCannotBeHydrated() {
        FacilityContext.setFacilityId(ACTIVE);
        var alias = patient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setSurvivingPatientId(SURVIVOR);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(SURVIVOR, ACTIVE)).thenReturn(
                Optional.empty(), Optional.of(patient(SURVIVOR, FOREIGN)), Optional.of(patient(PATIENT, ACTIVE)));
        for (int i = 0; i < 3; i++) {
            var response = controller.readFhirPatient(PATIENT);
            assertEquals(404, response.getStatusCode().value());
            assertNull(response.getBody());
        }
        verify(repo, times(3)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo, times(3)).findByIdAndFacilityId(SURVIVOR, ACTIVE);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(mpi, identifiers, demographics);
    }

    @Test void localReadHydratesOnlyAuthorizedAggregateAndPreservesEtag() {
        FacilityContext.setFacilityId(ACTIVE);
        var local = patient(PATIENT, ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(local));
        when(identifiers.findByPatientIdOrderByIdentifierSystemAsc(PATIENT)).thenReturn(List.of());
        when(demographics.findByPatientId(PATIENT)).thenReturn(Optional.empty());
        var response = controller.readFhirPatient(PATIENT);
        assertEquals(200, response.getStatusCode().value());
        assertEquals("W/\"" + local.getVersion() + "\"", response.getHeaders().getETag());
        assertEquals(PATIENT.toString(), FhirContext.forR4().newJsonParser()
                .parseResource(Patient.class, response.getBody()).getIdElement().getIdPart());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(identifiers).findByPatientIdOrderByIdentifierSystemAsc(PATIENT);
        verify(demographics).findByPatientId(PATIENT);
        verifyNoMoreInteractions(repo, identifiers, demographics);
        verifyNoInteractions(mpi);
    }

    @Test void sameFacilityAliasHydratesOnlySurvivor() {
        FacilityContext.setFacilityId(ACTIVE);
        var alias = patient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setSurvivingPatientId(SURVIVOR);
        var survivor = patient(SURVIVOR, ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(SURVIVOR, ACTIVE)).thenReturn(Optional.of(survivor));
        when(identifiers.findByPatientIdOrderByIdentifierSystemAsc(SURVIVOR)).thenReturn(List.of());
        when(demographics.findByPatientId(SURVIVOR)).thenReturn(Optional.empty());
        var response = controller.readFhirPatient(PATIENT);
        assertEquals(200, response.getStatusCode().value());
        assertEquals(SURVIVOR.toString(), FhirContext.forR4().newJsonParser()
                .parseResource(Patient.class, response.getBody()).getIdElement().getIdPart());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo).findByIdAndFacilityId(SURVIVOR, ACTIVE);
        verify(identifiers).findByPatientIdOrderByIdentifierSystemAsc(SURVIVOR);
        verify(demographics).findByPatientId(SURVIVOR);
        verifyNoMoreInteractions(repo, identifiers, demographics);
        verifyNoInteractions(mpi);
    }

    @Test void malformedAliasPointersCannotBeHydrated() {
        FacilityContext.setFacilityId(ACTIVE);
        var missingPointer = patient(PATIENT, ACTIVE);
        missingPointer.setGoldenRecord(false);
        var selfPointer = patient(PATIENT, ACTIVE);
        selfPointer.setGoldenRecord(false);
        selfPointer.setSurvivingPatientId(PATIENT);
        var goldenWithPointer = patient(PATIENT, ACTIVE);
        goldenWithPointer.setSurvivingPatientId(SURVIVOR);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(
                Optional.of(missingPointer), Optional.of(selfPointer), Optional.of(goldenWithPointer));
        for (int i = 0; i < 3; i++) {
            var response = controller.readFhirPatient(PATIENT);
            assertEquals(404, response.getStatusCode().value());
            assertNull(response.getBody());
        }
        verify(repo, times(3)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(mpi, identifiers, demographics);
    }

    @Test void inactiveNonGoldenAndChainedSurvivorsCannotBeHydrated() {
        FacilityContext.setFacilityId(ACTIVE);
        var alias = patient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false);
        alias.setSurvivingPatientId(SURVIVOR);
        var inactive = patient(SURVIVOR, ACTIVE);
        inactive.setActive(false);
        var nonGolden = patient(SURVIVOR, ACTIVE);
        nonGolden.setGoldenRecord(false);
        var chained = patient(SURVIVOR, ACTIVE);
        chained.setSurvivingPatientId(new UUID(0, 305));
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(SURVIVOR, ACTIVE)).thenReturn(
                Optional.of(inactive), Optional.of(nonGolden), Optional.of(chained));
        for (int i = 0; i < 3; i++) {
            var response = controller.readFhirPatient(PATIENT);
            assertEquals(404, response.getStatusCode().value());
            assertNull(response.getBody());
        }
        verify(repo, times(3)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo, times(3)).findByIdAndFacilityId(SURVIVOR, ACTIVE);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(mpi, identifiers, demographics);
    }

    @Test void inactiveDirectGoldenRecordRemainsReadable() {
        FacilityContext.setFacilityId(ACTIVE);
        var local = patient(PATIENT, ACTIVE);
        local.setActive(false);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(local));
        when(identifiers.findByPatientIdOrderByIdentifierSystemAsc(PATIENT)).thenReturn(List.of());
        when(demographics.findByPatientId(PATIENT)).thenReturn(Optional.empty());
        var response = controller.readFhirPatient(PATIENT);
        assertEquals(200, response.getStatusCode().value());
        assertFalse(FhirContext.forR4().newJsonParser()
                .parseResource(Patient.class, response.getBody()).getActive());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(identifiers).findByPatientIdOrderByIdentifierSystemAsc(PATIENT);
        verify(demographics).findByPatientId(PATIENT);
        verifyNoMoreInteractions(repo, identifiers, demographics);
        verifyNoInteractions(mpi);
    }

    @Test void readDeclaresPatientReadPermission() throws NoSuchMethodException {
        var method = FhirPatientController.class.getMethod("readFhirPatient", UUID.class);
        var permission = method.getAnnotation(PreAuthorize.class);
        assertNotNull(permission);
        assertEquals("hasAuthority('PERM_patient:read')", permission.value());
    }

    @Test void fuzzySearchWithoutTrustedFacilityIsDeniedBeforeServiceAccess() {
        var error = assertThrows(ResponseStatusException.class,
                () -> controller.fuzzySearch(ACTIVE, "Synthetic", 20));
        assertEquals(403, error.getStatusCode().value());
        verifyNoInteractions(mpi, repo, identifiers, demographics);
    }

    @Test void fuzzySearchWithConflictingFacilityIsDeniedBeforeServiceAccess() {
        FacilityContext.setFacilityId(ACTIVE);
        var error = assertThrows(ResponseStatusException.class,
                () -> controller.fuzzySearch(FOREIGN, "Synthetic", 20));
        assertEquals(403, error.getStatusCode().value());
        verifyNoInteractions(mpi, repo, identifiers, demographics);
    }

    @Test void fuzzySearchWithAuthorizedFacilityPreservesQueryLimitAndResults() {
        FacilityContext.setFacilityId(ACTIVE);
        var local = patient(PATIENT, ACTIVE);
        when(mpi.findByFacilityAndFuzzyName(ACTIVE, "Synthetic", 12)).thenReturn(List.of(local));
        assertEquals(List.of(local), controller.fuzzySearch(ACTIVE, "Synthetic", 12));
        verify(mpi).findByFacilityAndFuzzyName(ACTIVE, "Synthetic", 12);
        verifyNoMoreInteractions(mpi);
        verifyNoInteractions(repo, identifiers, demographics);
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
