package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientPhoneticIndexEntity;
import com.opeshealth.healthcore.mpi.fhir.FhirPatientController;
import com.opeshealth.healthcore.mpi.match.FellegiSunterMatcher;
import com.opeshealth.healthcore.mpi.service.MpiCommandService;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientPhoneticRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FhirPatientRestMatchFacilityScopeRegressionTest {
    private static final UUID LOCAL = new UUID(0, 501);
    private static final UUID FOREIGN = new UUID(0, 502);
    private static final LocalDate DOB = LocalDate.of(1990, 1, 1);
    private static final String FAMILY = "Synthetic";
    private static final String GIVEN = "Example";
    private final PatientRepository patients = mock(PatientRepository.class);
    private final PatientPhoneticRepository phonetics = mock(PatientPhoneticRepository.class);
    private final MpiCommandService service = new MpiCommandService(patients, null, null, phonetics, null, null, null);
    private final FhirPatientController controller = new FhirPatientController(service, patients);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    @Test void missingFacilityDeniesBeforeCandidateLookup() {
        var error = assertThrows(ResponseStatusException.class,
                () -> controller.match(FAMILY, GIVEN, DOB, "FEMALE", null));
        assertEquals(403, error.getStatusCode().value());
        verifyNoInteractions(patients, phonetics);
    }

    @Test void directServiceRejectsMissingAndConflictingScope() {
        assertThrows(SecurityException.class,
                () -> service.findProbabilisticMatchesInFacility(LOCAL, FAMILY, GIVEN, DOB, "FEMALE", null));
        FacilityContext.setFacilityId(LOCAL);
        assertThrows(SecurityException.class,
                () -> service.findProbabilisticMatchesInFacility(FOREIGN, FAMILY, GIVEN, DOB, "FEMALE", null));
        verifyNoInteractions(patients, phonetics);
    }

    @Test void emptyBlockDoesNotHydratePatients() {
        FacilityContext.setFacilityId(LOCAL);
        when(phonetics.findByFacilityAndFamilyMetaphoneAndBirthYearBetween(
                LOCAL, FellegiSunterMatcher.phoneticKey(FAMILY), 1988, 1992)).thenReturn(List.of());
        assertTrue(controller.match(FAMILY, GIVEN, DOB, "FEMALE", null).isEmpty());
        verifyNoInteractions(patients);
        verify(phonetics).findByFacilityAndFamilyMetaphoneAndBirthYearBetween(
                LOCAL, FellegiSunterMatcher.phoneticKey(FAMILY), 1988, 1992);
        verifyNoMoreInteractions(phonetics);
    }

    @Test void onlyAuthorizedActiveGoldenBlockedCandidateIsScored() {
        FacilityContext.setFacilityId(LOCAL);
        var local = patient(1, LOCAL);
        var foreign = patient(2, FOREIGN);
        var inactive = patient(3, LOCAL);
        inactive.setActive(false);
        var alias = patient(4, LOCAL);
        alias.setGoldenRecord(false);
        var unexpected = patient(5, LOCAL);
        var unowned = patient(6, null);
        var ids = List.of(local.getId(), foreign.getId(), inactive.getId(), alias.getId(), unowned.getId());
        when(phonetics.findByFacilityAndFamilyMetaphoneAndBirthYearBetween(
                LOCAL, FellegiSunterMatcher.phoneticKey(FAMILY), 1988, 1992))
                .thenReturn(ids.stream().map(FhirPatientRestMatchFacilityScopeRegressionTest::block).toList());
        when(patients.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(LOCAL, ids))
                .thenReturn(List.of(local, foreign, inactive, alias, unexpected, unowned));
        var results = controller.match(FAMILY, GIVEN, DOB, "FEMALE", null);
        assertEquals(1, results.size());
        assertSame(local, results.getFirst().candidate());
        assertEquals(FellegiSunterMatcher.score(FAMILY, GIVEN, DOB, "FEMALE", null, local),
                results.getFirst().score(), 0.0001);
        assertEquals(FellegiSunterMatcher.classify(results.getFirst().score()), results.getFirst().classification());
        verify(patients).findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(LOCAL, ids);
        verifyNoMoreInteractions(patients);
        verify(phonetics).findByFacilityAndFamilyMetaphoneAndBirthYearBetween(
                LOCAL, FellegiSunterMatcher.phoneticKey(FAMILY), 1988, 1992);
        verifyNoMoreInteractions(phonetics);
    }

    @Test void scopedBlockDeduplicatesPatientIdsAndDiscardsNullIds() {
        FacilityContext.setFacilityId(LOCAL);
        var local = patient(7, LOCAL);
        String key = FellegiSunterMatcher.phoneticKey(FAMILY);
        when(phonetics.findByFacilityAndFamilyMetaphoneAndBirthYearBetween(LOCAL, key, 1988, 1992))
                .thenReturn(List.of(block(local.getId()), block(null), block(local.getId())));
        when(patients.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(LOCAL, List.of(local.getId())))
                .thenReturn(List.of(local));
        var results = service.findProbabilisticMatchesInFacility(LOCAL, FAMILY, GIVEN, DOB, "FEMALE", null);
        assertEquals(1, results.size());
        assertSame(local, results.getFirst().candidate());
        verify(phonetics).findByFacilityAndFamilyMetaphoneAndBirthYearBetween(LOCAL, key, 1988, 1992);
        verifyNoMoreInteractions(phonetics);
        verify(patients).findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(LOCAL, List.of(local.getId()));
        verifyNoMoreInteractions(patients);
    }

    private static PatientPhoneticIndexEntity block(UUID id) {
        var block = new PatientPhoneticIndexEntity();
        block.setPatientId(id);
        return block;
    }

    private static PatientAggregateEntity patient(long id, UUID facility) {
        var patient = new PatientAggregateEntity();
        patient.setId(new UUID(0, id));
        patient.setFacilityId(facility);
        patient.setActive(true);
        patient.setGoldenRecord(true);
        patient.setFamilyName(FAMILY);
        patient.setGivenName(GIVEN);
        patient.setBirthDate(DOB);
        patient.setGender("FEMALE");
        return patient;
    }
}
