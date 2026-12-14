package com.opeshealth.healthcore.quickstart.graphql;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.quickstart.graphql.FhirGraphQlTypes.*;
import com.opeshealth.healthcore.quickstart.service.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.service.PatientService;
import org.junit.jupiter.api.*;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class FhirGraphQlFacilityScopeRegressionTest {
    private static final UUID ACTIVE = new UUID(0, 101);
    private static final UUID FOREIGN = new UUID(0, 102);
    private final PatientService patients = mock(PatientService.class);
    private final PractitionerService practitioners = mock(PractitionerService.class);
    private final EncounterService encounters = mock(EncounterService.class);
    private final ObservationService observations = mock(ObservationService.class);
    private final CdsHooksService cds = mock(CdsHooksService.class);
    private final FhirGraphQlController controller =
            new FhirGraphQlController(patients, practitioners, encounters, observations, cds);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private void rejectSearches(UUID requested) {
        assertThrows(AccessDeniedException.class, () -> controller.patients(
                new PatientFilterInput(null, requested, null, null, null, null, null, null, null, null, null, null, null), 0, 20));
        assertThrows(AccessDeniedException.class, () -> controller.practitioners(
                new PractitionerFilterInput(null, requested, null, null, null, null, null, null, null), 0, 20));
        assertThrows(AccessDeniedException.class, () -> controller.encounters(
                new EncounterFilterInput(null, requested, null, null, null, null, null, null, null, null), 0, 20));
        assertThrows(AccessDeniedException.class, () -> controller.observations(
                new ObservationFilterInput(null, requested, null, null, null, null, null, null, null, null, null, null), 0, 20));
    }

    private void rejectCreates(UUID requested) {
        assertThrows(AccessDeniedException.class, () -> controller.createPatient(
                new PatientCreateInput(requested, null, null, null, null, null, null, null, null, null, null, null)));
        assertThrows(AccessDeniedException.class, () -> controller.createPractitioner(
                new PractitionerCreateInput(requested, null, null, null, null, null, null, null, null, null, null, null, null, null)));
        assertThrows(AccessDeniedException.class, () -> controller.createEncounter(
                new EncounterCreateInput(requested, null, null, null, null, null, null, null, null, null)));
        assertThrows(AccessDeniedException.class, () -> controller.createObservation(
                new ObservationCreateInput(requested, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null)));
    }

    @Test void absentContextCannotBeSuppliedByCaller() {
        rejectSearches(null);
        rejectSearches(ACTIVE);
        rejectCreates(null);
        rejectCreates(ACTIVE);
        assertThrows(AccessDeniedException.class, () -> controller.updateEncounter(ACTIVE,
                new EncounterUpdateInput(null, null, null, null, null, null, null, null), null));
        verifyNoInteractions(patients, practitioners, encounters, observations, cds);
    }

    @Test void foreignFacilityRejectedBeforeAnyServiceCall() {
        FacilityContext.setFacilityId(ACTIVE);
        rejectSearches(FOREIGN);
        rejectCreates(FOREIGN);
        verifyNoInteractions(patients, practitioners, encounters, observations, cds);
    }

    @Test void omittedFacilityUsesActiveScopeAcrossSearches() {
        FacilityContext.setFacilityId(ACTIVE);
        when(patients.searchPatients(any())).thenReturn(new PatientService.PatientSearchResult(List.of(), 0, 0, 20));
        when(practitioners.searchPractitioners(any())).thenReturn(new PractitionerService.PractitionerSearchResult(List.of(), 0, 0, 20));
        when(encounters.searchEncounters(any())).thenReturn(new EncounterService.EncounterSearchResult(List.of(), 0, 0, 20));
        when(observations.searchObservations(any())).thenReturn(new ObservationService.ObservationSearchResult(List.of(), 0, 0, 20));
        controller.patients(null, 0, 20);
        controller.practitioners(null, 0, 20);
        controller.encounters(null, 0, 20);
        controller.observations(null, 0, 20);
        verify(patients).searchPatients(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(practitioners).searchPractitioners(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(encounters).searchEncounters(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(observations).searchObservations(argThat(c -> ACTIVE.equals(c.facilityId())));
    }

    private static final UUID PATIENT = new UUID(0, 103);

    private static GqlPatient patientParent(String facility) {
        return new GqlPatient(PATIENT.toString(), "Patient", null, List.of(), true,
                List.of(), List.of(), List.of(), null, null, null, null, facility);
    }

    private void rejectPatientChildren(String facility) {
        GqlPatient parent = patientParent(facility);
        assertThrows(AccessDeniedException.class,
                () -> controller.patientEncounters(parent, null, 20));
        assertThrows(AccessDeniedException.class,
                () -> controller.patientObservations(parent, null, null, 20));
    }

    @Test void patientChildrenRequireTrustedFacilityEvenWithValidParent() {
        rejectPatientChildren(ACTIVE.toString());
        verifyNoInteractions(patients, practitioners, encounters, observations, cds);
    }

    @Test void patientChildrenRejectForeignMissingAndMalformedParentScope() {
        FacilityContext.setFacilityId(ACTIVE);
        rejectPatientChildren(FOREIGN.toString());
        rejectPatientChildren(null);
        rejectPatientChildren("invalid-facility");
        verifyNoInteractions(patients, practitioners, encounters, observations, cds);
    }

    @Test void patientChildrenUseTrustedFacilityAndPatientReference() {
        FacilityContext.setFacilityId(ACTIVE);
        when(encounters.searchEncounters(any())).thenReturn(
                new EncounterService.EncounterSearchResult(List.of(), 0, 0, 20));
        when(observations.searchObservations(any())).thenReturn(
                new ObservationService.ObservationSearchResult(List.of(), 0, 0, 20));
        GqlPatient parent = patientParent(ACTIVE.toString());
        assertEquals(List.of(), controller.patientEncounters(parent, null, 20));
        assertEquals(List.of(), controller.patientObservations(parent, null, null, 20));
        verify(encounters).searchEncounters(argThat(c -> ACTIVE.equals(c.facilityId())
                && ("Patient/" + PATIENT).equals(c.patient())));
        verify(observations).searchObservations(argThat(c -> ACTIVE.equals(c.facilityId())
                && ("Patient/" + PATIENT).equals(c.patient())));
        verifyNoInteractions(patients, practitioners, cds);
    }

    @Test void patientReadRequiresActiveFacilityBeforeAnyRepositoryAccess() {
        var repo = mock(PatientRepository.class);
        var realController = new FhirGraphQlController(
                new PatientService(repo), practitioners, encounters, observations, cds);
        assertThrows(AccessDeniedException.class, () -> realController.patient(PATIENT));
        verifyNoInteractions(repo);
    }

    @Test void patientReadHydratesOnlyTheAuthorizedAggregateIncludingLocalMergePointer() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var realController = new FhirGraphQlController(
                new PatientService(repo), practitioners, encounters, observations, cds);
        UUID survivorId = new UUID(0, 104);
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(survivorId);
        var survivor = syntheticPatient(survivorId, ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.of(survivor));

        GqlPatient result = realController.patient(PATIENT);
        assertEquals(survivorId.toString(), result.id());
        assertEquals(ACTIVE.toString(), result.facilityId());
        assertEquals("Synthetic", result.name().get(0).family());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo).findByIdAndFacilityId(survivorId, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void patientReadRejectsMissingForeignAndForeignMergeTarget() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var realController = new FhirGraphQlController(
                new PatientService(repo), practitioners, encounters, observations, cds);
        UUID foreignId = new UUID(0, 105);
        var foreign = syntheticPatient(foreignId, FOREIGN);
        when(repo.findByIdAndFacilityId(foreignId, ACTIVE)).thenReturn(Optional.empty());
        assertThrows(NoSuchElementException.class, () -> realController.patient(foreignId));
        // Defend against an incorrectly scoped repository response as well.
        when(repo.findByIdAndFacilityId(foreignId, ACTIVE)).thenReturn(Optional.of(foreign));
        assertThrows(NoSuchElementException.class, () -> realController.patient(foreignId));
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(foreignId);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        assertThrows(NoSuchElementException.class, () -> realController.patient(PATIENT));
        verify(repo, times(3)).findByIdAndFacilityId(foreignId, ACTIVE);
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void patientPageHydratesOnlyWithinTrustedFacilityAndPreservesPagination() {
        FacilityContext.setFacilityId(ACTIVE);
        var row = syntheticPatient(PATIENT, ACTIVE);
        var fhir = new org.hl7.fhir.r4.model.Patient();
        fhir.setId("Patient/" + PATIENT);
        fhir.addName().setFamily("Synthetic");
        when(patients.searchPatients(any())).thenReturn(
                new PatientService.PatientSearchResult(List.of(row), 7, 2, 1));
        when(patients.getFhirPatientByIdInFacility(PATIENT, ACTIVE)).thenReturn(fhir);

        GqlPatientConnection page = controller.patients(null, 2, 1);
        assertEquals(7, page.total());
        assertEquals(2, page.offset());
        assertEquals(1, page.count());
        assertEquals(1, page.items().size());
        assertEquals(PATIENT.toString(), page.items().get(0).id());
        assertEquals(ACTIVE.toString(), page.items().get(0).facilityId());
        verify(patients).searchPatients(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(patients).getFhirPatientByIdInFacility(PATIENT, ACTIVE);
        verifyNoMoreInteractions(patients);
    }

    @Test void patientPageRejectsForeignOrUnownedRowsBeforeAnyHydration() {
        FacilityContext.setFacilityId(ACTIVE);
        var local = syntheticPatient(PATIENT, ACTIVE);
        var foreign = syntheticPatient(new UUID(0, 106), FOREIGN);
        var unowned = syntheticPatient(new UUID(0, 107), null);
        for (var invalid : List.of(foreign, unowned)) {
            when(patients.searchPatients(any())).thenReturn(
                    new PatientService.PatientSearchResult(List.of(local, invalid), 2, 0, 20));
            assertThrows(AccessDeniedException.class, () -> controller.patients(null, 0, 20));
        }
        verify(patients, times(2)).searchPatients(argThat(c -> ACTIVE.equals(c.facilityId())));
        verifyNoMoreInteractions(patients);
    }

    @Test void patientPageFailsClosedWhenScopedHydrationCannotResolveRecord() {
        FacilityContext.setFacilityId(ACTIVE);
        when(patients.searchPatients(any())).thenReturn(
                new PatientService.PatientSearchResult(List.of(syntheticPatient(PATIENT, ACTIVE)), 1, 0, 20));
        when(patients.getFhirPatientByIdInFacility(PATIENT, ACTIVE))
                .thenThrow(new NoSuchElementException("Patient not found"));
        assertThrows(NoSuchElementException.class, () -> controller.patients(null, 0, 20));
        verify(patients).searchPatients(argThat(c -> ACTIVE.equals(c.facilityId())));
        verify(patients).getFhirPatientByIdInFacility(PATIENT, ACTIVE);
        verifyNoMoreInteractions(patients);
    }

    private static PatientService.PatientSearchCriteria exactPatientSearch(UUID id, UUID facility) {
        return new PatientService.PatientSearchCriteria(id, facility, null, null, null, null,
                null, null, null, null, null, 0, 20);
    }

    @Test void exactPatientSearchUsesActiveScopeWhenCallerOmitsFacility() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        var row = syntheticPatient(PATIENT, ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(row));
        var result = service.searchPatients(exactPatientSearch(PATIENT, null));
        assertEquals(1, result.total());
        assertEquals(List.of(row), result.patients());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void exactPatientSearchRejectsForeignRequestedFacilityBeforeRepositoryAccess() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        assertThrows(AccessDeniedException.class,
                () -> service.searchPatients(exactPatientSearch(PATIENT, FOREIGN)));
        verifyNoInteractions(repo);
    }

    @Test void exactPatientSearchCannotFollowForeignAliasOrAcceptForeignRepositoryRow() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        UUID survivorId = new UUID(0, 108);
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(survivorId);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.empty());
        var criteria = exactPatientSearch(PATIENT, ACTIVE);
        assertEquals(0, service.searchPatients(criteria).total());
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE))
                .thenReturn(Optional.of(syntheticPatient(survivorId, FOREIGN)));
        assertTrue(service.searchPatients(criteria).patients().isEmpty());
        var local = syntheticPatient(survivorId, ACTIVE);
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.of(local));
        assertEquals(List.of(local), service.searchPatients(criteria).patients());
        verify(repo, times(3)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo, times(3)).findByIdAndFacilityId(survivorId, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void nonIdSearchUsesTrustedScopeAndExcludesForeignCandidatesBeforeResolvingAliases() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        var local = syntheticPatient(PATIENT, ACTIVE);
        var foreign = syntheticPatient(new UUID(0, 109), FOREIGN);
        foreign.setGoldenRecord(false);
        foreign.setSurvivingPatientId(PATIENT);
        var unowned = syntheticPatient(new UUID(0, 110), null);
        when(repo.findByFacilityId(ACTIVE)).thenReturn(List.of(local, foreign, unowned));
        var result = service.searchPatients(exactPatientSearch(null, null));
        assertEquals(List.of(local), result.patients());
        assertEquals(1, result.total());
        verify(repo).findByFacilityId(ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void nonIdSearchRejectsConflictingScopeBeforeRepositoryAccess() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        assertThrows(AccessDeniedException.class,
                () -> service.searchPatients(exactPatientSearch(null, FOREIGN)));
        verifyNoInteractions(repo);
    }

    @Test void nonIdSearchResolvesOnlyLocalSurvivorAndNeverFallsBackToAlias() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        UUID survivorId = new UUID(0, 111);
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(survivorId);
        when(repo.findByFacilityId(ACTIVE)).thenReturn(List.of(alias));
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.empty());
        var criteria = exactPatientSearch(null, ACTIVE);
        assertEquals(0, service.searchPatients(criteria).total());
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE))
                .thenReturn(Optional.of(syntheticPatient(survivorId, FOREIGN)));
        assertTrue(service.searchPatients(criteria).patients().isEmpty());
        var survivor = syntheticPatient(survivorId, ACTIVE);
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.of(survivor));
        assertEquals(List.of(survivor), service.searchPatients(criteria).patients());
        verify(repo, times(3)).findByFacilityId(ACTIVE);
        verify(repo, times(3)).findByIdAndFacilityId(survivorId, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void nonIdSearchRejectsForeignBlindIndexPatientBeforeIdentifierHydration() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var identifiers = mock(com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientIdentifierRepository.class);
        var service = new PatientService(repo, identifiers, null);
        UUID foreignId = new UUID(0, 112);
        String blind = com.opeshealth.healthcore.security.crypto.PiiVaultCrypto.blindIndex("SYN-ONLY");
        // Simulate a stale or defective scoped projection returning a foreign ID.
        when(identifiers.findPatientIdsByFacilityAndIdentifier(ACTIVE, "urn:synthetic:test", blind))
                .thenReturn(List.of(foreignId));
        when(repo.findByIdAndFacilityId(foreignId, ACTIVE))
                .thenReturn(Optional.of(syntheticPatient(foreignId, FOREIGN)));
        var criteria = new PatientService.PatientSearchCriteria(null, null, "urn:synthetic:test|SYN-ONLY",
                null, null, null, null, null, null, null, null, 0, 20);
        assertEquals(0, service.searchPatients(criteria).total());
        verify(repo).findByIdAndFacilityId(foreignId, ACTIVE);
        verify(identifiers).findPatientIdsByFacilityAndIdentifier(ACTIVE, "urn:synthetic:test", blind);
        verify(identifiers, never()).findByIdentifierSystemAndBlindIndex(anyString(), anyString());
        verify(identifiers, never()).findByPatientId(foreignId);
        verify(repo, never()).findById(any());
        verify(repo, never()).findAll();
        verifyNoMoreInteractions(repo, identifiers);
    }

    @Test void patientDeactivationRequiresTrustedFacilityBeforeAnyRepositoryAccess() {
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        var realController = new FhirGraphQlController(service, practitioners, encounters, observations, cds);
        assertThrows(AccessDeniedException.class, () -> realController.deactivatePatient(PATIENT));
        assertThrows(AccessDeniedException.class, () -> service.deactivatePatientInFacility(PATIENT, ACTIVE));
        FacilityContext.setFacilityId(ACTIVE);
        assertThrows(AccessDeniedException.class, () -> service.deactivatePatientInFacility(PATIENT, FOREIGN));
        verifyNoInteractions(repo);
    }

    @Test void patientDeactivationRejectsForeignMissingAndIncorrectRepositoryResponse() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var realController = new FhirGraphQlController(
                new PatientService(repo), practitioners, encounters, observations, cds);
        var foreign = syntheticPatient(PATIENT, FOREIGN);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.empty(), Optional.of(foreign));
        assertThrows(NoSuchElementException.class, () -> realController.deactivatePatient(PATIENT));
        assertThrows(NoSuchElementException.class, () -> realController.deactivatePatient(PATIENT));
        assertTrue(foreign.isActive());
        verify(repo, times(2)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void patientDeactivationRejectsForeignSurvivorWithoutMutation() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var realController = new FhirGraphQlController(
                new PatientService(repo), practitioners, encounters, observations, cds);
        UUID survivorId = new UUID(0, 301);
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(survivorId);
        var foreign = syntheticPatient(survivorId, FOREIGN);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.of(foreign));
        assertThrows(NoSuchElementException.class, () -> realController.deactivatePatient(PATIENT));
        assertFalse(alias.isActive());
        assertFalse(alias.isGoldenRecord());
        assertEquals(survivorId, alias.getSurvivingPatientId());
        assertTrue(foreign.isActive());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo).findByIdAndFacilityId(survivorId, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void patientDeactivationUpdatesOnlyAuthorizedLocalSurvivor() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var realController = new FhirGraphQlController(
                new PatientService(repo), practitioners, encounters, observations, cds);
        UUID survivorId = new UUID(0, 302);
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(survivorId);
        var survivor = syntheticPatient(survivorId, ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.of(survivor));
        when(repo.save(survivor)).thenReturn(survivor);
        var result = realController.deactivatePatient(PATIENT);
        assertEquals(survivorId.toString(), result.id());
        assertEquals("inactive", result.status());
        assertFalse(alias.isActive());
        assertFalse(alias.isGoldenRecord());
        assertEquals(survivorId, alias.getSurvivingPatientId());
        assertFalse(survivor.isActive());
        verify(repo).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo).findByIdAndFacilityId(survivorId, ACTIVE);
        verify(repo).save(survivor);
        verifyNoMoreInteractions(repo);
    }

    private static PatientUpdateInput patientUpdate(UUID facility) {
        return new PatientUpdateInput(facility, "Updated", null, null, null, null, null, null, null);
    }

    @Test void patientUpdateRejectsMissingOrConflictingFacilityBeforeServiceAccess() {
        assertThrows(AccessDeniedException.class, () -> controller.updatePatient(PATIENT, patientUpdate(ACTIVE), null));
        FacilityContext.setFacilityId(ACTIVE);
        assertThrows(AccessDeniedException.class, () -> controller.updatePatient(PATIENT, patientUpdate(FOREIGN), null));
        verifyNoInteractions(patients);
    }

    @Test void scopedPatientPatchRejectsForeignAndMissingRecordsBeforePatchOrMutation() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        java.util.function.Function<org.hl7.fhir.r4.model.Patient, String> patch = p -> {
            fail("Unauthorized patch must not execute");
            return null;
        };
        assertThrows(AccessDeniedException.class, () -> service.patchFhirPatientInFacility(PATIENT, FOREIGN, null, patch));
        var foreign = syntheticPatient(PATIENT, FOREIGN);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.empty(), Optional.of(foreign));
        assertThrows(NoSuchElementException.class, () -> service.patchFhirPatientInFacility(PATIENT, ACTIVE, null, patch));
        assertThrows(NoSuchElementException.class, () -> service.patchFhirPatientInFacility(PATIENT, ACTIVE, null, patch));
        assertEquals("Synthetic", foreign.getFamilyName());
        verify(repo, times(2)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void scopedPatientPatchRejectsForeignSurvivorAndStaleVersionBeforePatch() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var service = new PatientService(repo);
        UUID survivorId = new UUID(0, 303);
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(survivorId);
        var foreign = syntheticPatient(survivorId, FOREIGN);
        var local = syntheticPatient(survivorId, ACTIVE);
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(survivorId, ACTIVE)).thenReturn(Optional.of(foreign), Optional.of(local));
        java.util.function.Function<org.hl7.fhir.r4.model.Patient, String> patch = p -> {
            fail("Rejected patch must not execute");
            return null;
        };
        assertThrows(NoSuchElementException.class, () -> service.patchFhirPatientInFacility(PATIENT, ACTIVE, null, patch));
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> service.patchFhirPatientInFacility(PATIENT, ACTIVE, Long.toString(local.getVersion() + 1), patch));
        assertEquals("Synthetic", local.getFamilyName());
        verify(repo, times(2)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verify(repo, times(2)).findByIdAndFacilityId(survivorId, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    @Test void patientUpdateDelegatesPartialChangeAndVersionToScopedService() {
        FacilityContext.setFacilityId(ACTIVE);
        var existing = new org.hl7.fhir.r4.model.Patient();
        existing.setId(PATIENT.toString());
        existing.setActive(true);
        existing.addName().setFamily("Synthetic").addGiven("Patient");
        when(patients.patchFhirPatientInFacility(eq(PATIENT), eq(ACTIVE), eq("0"), any()))
                .thenAnswer(invocation -> {
                    java.util.function.Function<org.hl7.fhir.r4.model.Patient, String> patch = invocation.getArgument(3);
                    var updated = ca.uhn.fhir.context.FhirContext.forR4().newJsonParser()
                            .parseResource(org.hl7.fhir.r4.model.Patient.class, patch.apply(existing));
                    assertEquals("Updated", updated.getNameFirstRep().getFamily());
                    assertEquals("Patient", updated.getNameFirstRep().getGivenAsSingleString());
                    assertTrue(updated.getActive());
                    return updated;
                });
        var result = controller.updatePatient(PATIENT, patientUpdate(null), "0");
        assertEquals(ACTIVE.toString(), result.facilityId());
        verify(patients).patchFhirPatientInFacility(eq(PATIENT), eq(ACTIVE), eq("0"), any());
        verifyNoMoreInteractions(patients);
    }

    @Test void malformedActiveAliasCannotRedirectGraphQlReadOrDeactivation() {
        FacilityContext.setFacilityId(ACTIVE);
        var repo = mock(PatientRepository.class);
        var realController = new FhirGraphQlController(
                new PatientService(repo), practitioners, encounters, observations, cds);
        UUID survivorId = new UUID(0, 304);
        var alias = syntheticPatient(PATIENT, ACTIVE);
        alias.setGoldenRecord(false);
        alias.setSurvivingPatientId(survivorId);
        assertTrue(alias.isActive());
        when(repo.findByIdAndFacilityId(PATIENT, ACTIVE)).thenReturn(Optional.of(alias));

        assertThrows(NoSuchElementException.class, () -> realController.patient(PATIENT));
        assertThrows(NoSuchElementException.class, () -> realController.deactivatePatient(PATIENT));
        assertTrue(alias.isActive());
        assertFalse(alias.isGoldenRecord());
        assertEquals(survivorId, alias.getSurvivingPatientId());
        verify(repo, times(2)).findByIdAndFacilityId(PATIENT, ACTIVE);
        verifyNoMoreInteractions(repo);
    }

    private static PatientAggregateEntity syntheticPatient(UUID id, UUID facility) {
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
