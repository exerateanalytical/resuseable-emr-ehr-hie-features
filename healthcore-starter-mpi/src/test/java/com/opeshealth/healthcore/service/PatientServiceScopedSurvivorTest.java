package com.opeshealth.healthcore.service;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientIdentifierRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientDemographicsRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatientServiceScopedSurvivorTest {
    private static final UUID FACILITY = new UUID(0, 101);
    private static final UUID ALIAS = new UUID(0, 201);
    private static final UUID SURVIVOR = new UUID(0, 202);
    private final PatientRepository repo = mock(PatientRepository.class);
    private final PatientIdentifierRepository identifiers = mock(PatientIdentifierRepository.class);
    private final PatientDemographicsRepository demographics = mock(PatientDemographicsRepository.class);
    private final PatientService service = new PatientService(repo, identifiers, demographics);
    private UUID previous;

    @BeforeEach void setScope() {
        previous = FacilityContext.getFacilityId().orElse(null);
        FacilityContext.setFacilityId(FACILITY);
    }

    @AfterEach void restoreScope() {
        FacilityContext.clear();
        if (previous != null) FacilityContext.setFacilityId(previous);
    }

    private PatientAggregateEntity patient(UUID id, boolean active, boolean golden, UUID pointer) {
        PatientAggregateEntity p = mock(PatientAggregateEntity.class);
        when(p.getId()).thenReturn(id);
        when(p.getFacilityId()).thenReturn(FACILITY);
        when(p.isActive()).thenReturn(active);
        when(p.isGoldenRecord()).thenReturn(golden);
        when(p.getSurvivingPatientId()).thenReturn(pointer);
        return p;
    }

    private PatientService.PatientSearchCriteria criteria(UUID id) {
        return new PatientService.PatientSearchCriteria(id, FACILITY, null, null,
                null, null, null, null, null, null, null, 0, 20);
    }

    @Test void activeAliasCannotRedirectPatientReadOrSearch() {
        var alias = patient(ALIAS, true, false, SURVIVOR);
        when(repo.findByIdAndFacilityId(ALIAS, FACILITY)).thenReturn(Optional.of(alias));
        when(repo.findByFacilityId(FACILITY)).thenReturn(List.of(alias));

        assertThrows(NoSuchElementException.class,
                () -> service.getFhirPatientByIdInFacility(ALIAS, FACILITY));
        assertTrue(service.findPatientById(ALIAS).isEmpty());
        assertTrue(service.searchPatients(criteria(ALIAS)).patients().isEmpty());
        assertTrue(service.searchPatients(criteria(null)).patients().isEmpty());
        assertTrue(service.searchFhirBundle(criteria(null)).getEntry().isEmpty());
        verify(repo, never()).findByIdAndFacilityId(SURVIVOR, FACILITY);
        verify(repo, never()).findById(any());
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void malformedSourceRejectedByReadAndSearchBeforeHydration() {
        for (var bad : List.of(patient(ALIAS, false, false, null),
                patient(ALIAS, false, false, ALIAS),
                patient(ALIAS, true, true, SURVIVOR))) {
            when(repo.findByIdAndFacilityId(ALIAS, FACILITY)).thenReturn(Optional.of(bad));
            when(repo.findByFacilityId(FACILITY)).thenReturn(List.of(bad));
            assertThrows(NoSuchElementException.class,
                    () -> service.getFhirPatientByIdInFacility(ALIAS, FACILITY));
            assertTrue(service.searchPatients(criteria(ALIAS)).patients().isEmpty());
            assertTrue(service.searchPatients(criteria(null)).patients().isEmpty());
        }
        verify(repo, never()).findByIdAndFacilityId(SURVIVOR, FACILITY);
        verify(repo, never()).findById(any());
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void invalidSurvivorsRejectedByReadAndSearchBeforeHydration() {
        var alias = patient(ALIAS, false, false, SURVIVOR);
        when(repo.findByIdAndFacilityId(ALIAS, FACILITY)).thenReturn(Optional.of(alias));
        when(repo.findByFacilityId(FACILITY)).thenReturn(List.of(alias));
        var foreign = patient(SURVIVOR, true, true, null);
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 999));
        for (var bad : List.of(patient(SURVIVOR, false, true, null),
                patient(SURVIVOR, true, false, null),
                patient(SURVIVOR, true, true, ALIAS), foreign,
                patient(new UUID(0, 998), true, true, null))) {
            when(repo.findByIdAndFacilityId(SURVIVOR, FACILITY)).thenReturn(Optional.of(bad));
            assertThrows(NoSuchElementException.class,
                    () -> service.getFhirPatientByIdInFacility(ALIAS, FACILITY));
            assertTrue(service.searchPatients(criteria(ALIAS)).patients().isEmpty());
            assertTrue(service.searchPatients(criteria(null)).patients().isEmpty());
        }
        when(repo.findByIdAndFacilityId(SURVIVOR, FACILITY)).thenReturn(Optional.empty());
        assertThrows(NoSuchElementException.class,
                () -> service.getFhirPatientByIdInFacility(ALIAS, FACILITY));
        assertTrue(service.searchPatients(criteria(null)).patients().isEmpty());
        verify(repo, never()).findById(any());
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void eligibleSurvivorAndDirectInactiveGoldenRemainReadable() {
        var alias = patient(ALIAS, false, false, SURVIVOR);
        var survivor = patient(SURVIVOR, true, true, null);
        when(repo.findByIdAndFacilityId(ALIAS, FACILITY)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(SURVIVOR, FACILITY)).thenReturn(Optional.of(survivor));
        when(repo.findByFacilityId(FACILITY)).thenReturn(List.of(alias, survivor));
        assertSame(survivor, service.getPatientByIdInFacility(ALIAS, FACILITY));
        assertEquals(List.of(survivor), service.searchPatients(criteria(ALIAS)).patients());
        assertEquals(List.of(survivor), service.searchPatients(criteria(null)).patients());
        var inactive = patient(ALIAS, false, true, null);
        when(repo.findByIdAndFacilityId(ALIAS, FACILITY)).thenReturn(Optional.of(inactive));
        assertSame(inactive, service.getPatientByIdInFacility(ALIAS, FACILITY));
        verify(repo, never()).findById(any());
    }

    @Test void scopedIdentifierSearchUsesProjectionAndRechecksOwnership() {
        String system = "urn:synthetic";
        String value = "SYNTHETIC-IDENTIFIER";
        String blind = com.opeshealth.healthcore.security.crypto.PiiVaultCrypto.blindIndex(value);
        UUID foreignId = new UUID(0, 999);
        var good = patient(SURVIVOR, true, true, null);
        var foreign = patient(foreignId, true, true, null);
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 998));
        var identifier = mock(com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientIdentifierEntity.class);
        when(identifier.getIdentifierSystem()).thenReturn(system);
        when(identifier.getBlindIndex()).thenReturn(blind);
        when(identifiers.findPatientIdsByFacilityAndIdentifier(FACILITY, system, blind))
                .thenReturn(List.of(foreignId, SURVIVOR, SURVIVOR));
        when(repo.findByIdAndFacilityId(foreignId, FACILITY)).thenReturn(Optional.of(foreign));
        when(repo.findByIdAndFacilityId(SURVIVOR, FACILITY)).thenReturn(Optional.of(good));
        when(identifiers.findByPatientId(SURVIVOR)).thenReturn(List.of(identifier));
        var query = new PatientService.PatientSearchCriteria(null, FACILITY, system + "|" + value,
                null, null, null, null, null, null, null, null, 0, 20);

        assertEquals(List.of(good), service.searchPatients(query).patients());
        verify(identifiers, never()).findByIdentifierSystemAndBlindIndex(anyString(), anyString());
        verify(identifiers, never()).findByPatientId(foreignId);
        verify(repo, never()).findById(any());
        verify(repo, never()).findAll();
        verify(repo, never()).findByFacilityId(FACILITY);
    }

    @Test void scopedIdentifierSearchWithNoProjectionRetainsScopedFallback() {
        String system = "urn:synthetic";
        String value = "SYNTHETIC-IDENTIFIER";
        String blind = com.opeshealth.healthcore.security.crypto.PiiVaultCrypto.blindIndex(value);
        when(identifiers.findPatientIdsByFacilityAndIdentifier(FACILITY, system, blind))
                .thenReturn(List.of());
        when(repo.findByFacilityId(FACILITY)).thenReturn(List.of());
        var query = new PatientService.PatientSearchCriteria(null, FACILITY, system + "|" + value,
                null, null, null, null, null, null, null, null, 0, 20);

        assertTrue(service.searchPatients(query).patients().isEmpty());
        verify(repo).findByFacilityId(FACILITY);
        verify(identifiers, never()).findByIdentifierSystemAndBlindIndex(anyString(), anyString());
        verify(repo, never()).findById(any());
        verify(repo, never()).findAll();
    }

    @Test void legacyReadsHonorActiveFacilityAndRejectForeignRecords() {
        var alias = patient(ALIAS, false, false, SURVIVOR);
        var survivor = patient(SURVIVOR, true, true, null);
        when(repo.findByIdAndFacilityId(ALIAS, FACILITY)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(SURVIVOR, FACILITY)).thenReturn(Optional.of(survivor));
        assertSame(survivor, service.getPatientById(ALIAS));
        assertSame(survivor, service.findPatientById(ALIAS).orElseThrow());

        var foreign = patient(SURVIVOR, true, true, null);
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 999));
        when(repo.findByIdAndFacilityId(SURVIVOR, FACILITY)).thenReturn(Optional.of(foreign));
        assertThrows(NoSuchElementException.class, () -> service.getPatientById(ALIAS));
        assertTrue(service.findPatientById(ALIAS).isEmpty());
        assertThrows(NoSuchElementException.class, () -> service.getFhirPatientById(ALIAS));
        assertThrows(NoSuchElementException.class, () -> service.deactivatePatient(ALIAS));
        assertThrows(NoSuchElementException.class, () -> service.deletePatient(ALIAS));
        verify(repo, never()).findById(any());
        verify(repo, never()).save(any());
        verify(repo, never()).deleteById(any());
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void directAndFhirCreationGenerateDistinctRandomUuidMrns() {
        when(repo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(demographics.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var generated = new HashSet<String>();
        for (int i = 0; i < 2; i++) {
            var entity = new PatientAggregateEntity();
            entity.setFamilyName("Synthetic");
            entity.setGivenName("Fixture");
            entity.setBirthDate(java.time.LocalDate.of(2000, 1, 1));
            entity.setGender("male");
            if (i == 1) entity.setMrn("   ");
            service.createPatient(entity);
            service.createFromFhirJson(FACILITY, """
                    {"resourceType":"Patient","name":[{"family":"Synthetic","given":["Fixture"]}],
                    "birthDate":"2000-01-01","gender":"male"}
                    """);
        }
        var patients = org.mockito.ArgumentCaptor.forClass(PatientAggregateEntity.class);
        verify(repo, times(4)).save(patients.capture());
        for (var patient : patients.getAllValues()) {
            assertEquals(FACILITY, patient.getFacilityId());
            assertTrue(patient.getMrn().startsWith("OPES-"));
            assertEquals(41, patient.getMrn().length());
            assertEquals(4, UUID.fromString(patient.getMrn().substring(5)).version());
            assertTrue(generated.add(patient.getMrn()));
        }
    }

    @Test void creationOutboxSerializesExternalMrnAsOneJsonString() throws Exception {
        String mrn = "SYN-\"quoted\"\\path";
        var outbox = mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class);
        var scoped = new PatientService(repo, identifiers, demographics, null, outbox);
        var entity = new PatientAggregateEntity();
        entity.setMrn(mrn);
        entity.setFamilyName("Synthetic");
        entity.setGivenName("Fixture");
        entity.setBirthDate(java.time.LocalDate.of(2000, 1, 1));
        entity.setGender("male");
        when(repo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var saved = scoped.createPatient(entity);
        var event = org.mockito.ArgumentCaptor.forClass(
                com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity.class);
        verify(outbox).save(event.capture());
        var payload = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(event.getValue().getPayloadJson());
        assertEquals(2, payload.size());
        assertEquals(saved.getId().toString(), payload.get("patientId").asText());
        assertEquals(mrn, payload.get("mrn").asText());
        assertEquals(FACILITY, event.getValue().getFacilityId());
    }

    @Test void patientMutationOutboxEventsRetainAuthorizedFacilityAcrossScopeChanges() {
        var outbox = mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class);
        var scoped = new PatientService(repo, identifiers, demographics, null, outbox);
        var local = new PatientAggregateEntity();
        local.setFacilityId(FACILITY);
        var other = new PatientAggregateEntity();
        UUID otherFacility = new UUID(0, 303);
        other.setFacilityId(otherFacility);
        when(repo.findByIdAndFacilityId(local.getId(), FACILITY)).thenReturn(Optional.of(local));
        when(repo.findByIdAndFacilityId(other.getId(), otherFacility)).thenReturn(Optional.of(other));
        when(repo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        scoped.deactivatePatient(local.getId());
        FacilityContext.setFacilityId(otherFacility);
        assertThrows(NoSuchElementException.class, () -> scoped.deletePatient(local.getId()));
        scoped.deactivatePatientInFacility(other.getId(), otherFacility);
        scoped.deletePatient(other.getId());

        var events = org.mockito.ArgumentCaptor.forClass(
                com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity.class);
        verify(outbox, times(3)).save(events.capture());
        assertEquals(List.of(FACILITY, otherFacility, otherFacility), events.getAllValues().stream()
                .map(com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity::getFacilityId).toList());
        assertEquals(List.of(local.getId(), other.getId(), other.getId()), events.getAllValues().stream()
                .map(com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity::getAggregateId).toList());
        assertEquals(List.of("PatientDeactivatedEvent", "PatientDeactivatedEvent", "PatientDeletedEvent"),
                events.getAllValues().stream()
                        .map(com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity::getEventType).toList());
        verify(repo, never()).deleteById(local.getId());
        verify(repo).deleteById(other.getId());
    }

    @Test void aggregateChronologyRejectsDeathBeforeBirthBeforeRegistrationPersistence() {
        var outbox = mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class);
        var scoped = new PatientService(repo, identifiers, demographics, null, outbox);
        var entity = new PatientAggregateEntity();
        entity.setFacilityId(FACILITY);
        entity.setMrn("SYNTHETIC-CHRONOLOGY");
        entity.setFamilyName("Synthetic");
        entity.setGivenName("Fixture");
        var birth = java.time.LocalDate.of(2000, 1, 2);
        var zone = java.time.ZoneId.systemDefault();
        entity.setBirthDate(birth);
        entity.setGender("male");
        entity.setDeceased(true);
        entity.setDeceasedAt(birth.minusDays(1).atTime(12, 0).atZone(zone).toInstant());

        var rejected = assertThrows(IllegalArgumentException.class, () -> scoped.createPatient(entity));
        assertEquals("Patient deceasedDateTime cannot precede birthDate", rejected.getMessage());
        verifyNoInteractions(repo, identifiers, demographics, outbox);

        entity.setDeceasedAt(birth.atTime(12, 0).atZone(zone).toInstant());
        assertDoesNotThrow(() -> scoped.validateEntity(entity));
        entity.setDeceasedAt(birth.plusDays(1).atTime(12, 0).atZone(zone).toInstant());
        assertDoesNotThrow(() -> scoped.validateEntity(entity));
        entity.setDeceasedAt(null);
        assertDoesNotThrow(() -> scoped.validateEntity(entity));
    }

    @Test void partialFhirUpdateCannotMoveBirthAfterRecordedDeath() {
        var outbox = mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class);
        var scoped = new PatientService(repo, identifiers, demographics, null, outbox);
        var existing = new PatientAggregateEntity();
        existing.setFacilityId(FACILITY);
        existing.setMrn("SYNTHETIC-CHRONOLOGY");
        existing.setFamilyName("Synthetic");
        existing.setGivenName("Fixture");
        existing.setGender("MALE");
        existing.setBirthDate(java.time.LocalDate.of(2000, 1, 1));
        existing.setActive(true);
        existing.setGoldenRecord(true);
        existing.setDeceased(true);
        existing.setDeceasedAt(java.time.LocalDate.of(2001, 1, 1)
                .atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant());
        when(repo.findByIdAndFacilityId(existing.getId(), FACILITY)).thenReturn(Optional.of(existing));

        String incoming = """
                {"resourceType":"Patient","name":[{"family":"Synthetic","given":["Fixture"]}],
                 "gender":"male","birthDate":"2002-01-01"}
                """;
        var rejected = assertThrows(IllegalArgumentException.class,
                () -> scoped.updateFromFhirJson(existing.getId(), incoming, null));
        assertEquals("Patient deceasedDateTime cannot precede birthDate", rejected.getMessage());
        verify(repo, never()).save(any());
        verifyNoInteractions(identifiers, demographics, outbox);
    }

    @Test void malformedFhirVersionTokensCannotReachMutationOrPatchCallback() {
        var outbox = mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class);
        var scoped = new PatientService(repo, identifiers, demographics, null, outbox);
        var existing = new PatientAggregateEntity();
        existing.setFacilityId(FACILITY);
        existing.setMrn("SYNTHETIC-VERSION");
        existing.setFamilyName("Synthetic");
        existing.setGivenName("Fixture");
        existing.setBirthDate(java.time.LocalDate.of(2000, 1, 1));
        existing.setGender("MALE");
        existing.setActive(true);
        existing.setGoldenRecord(true);
        when(repo.findByIdAndFacilityId(existing.getId(), FACILITY)).thenReturn(Optional.of(existing));
        String version = Long.toString(existing.getVersion());
        var stale = org.springframework.dao.OptimisticLockingFailureException.class;
        for (String invalid : List.of("W/W/\"" + version + "\"", "\"" + version,
                version + "\"", "W/" + version, "\"\"" + version + "\"\"",
                "W/\" " + version + " \"", Long.toString(existing.getVersion() + 1))) {
            assertThrows(stale, () -> scoped.updateFromFhirJson(existing.getId(), "{}", invalid));
            assertThrows(stale, () -> scoped.patchFhirPatientInFacility(existing.getId(), FACILITY,
                    invalid, patient -> { fail("Rejected version must not invoke patch callback"); return "{}"; }));
        }
        verify(repo, never()).save(any());
        verifyNoInteractions(identifiers, demographics, outbox);
    }

    @Test void validFhirVersionTokensStillReachPatchCallback() {
        var existing = new PatientAggregateEntity();
        existing.setFacilityId(FACILITY);
        existing.setMrn("SYNTHETIC-VERSION");
        existing.setFamilyName("Synthetic");
        existing.setGivenName("Fixture");
        existing.setBirthDate(java.time.LocalDate.of(2000, 1, 1));
        existing.setGender("MALE");
        existing.setActive(true);
        existing.setGoldenRecord(true);
        when(repo.findByIdAndFacilityId(existing.getId(), FACILITY)).thenReturn(Optional.of(existing));
        String version = Long.toString(existing.getVersion());
        var reached = new IllegalStateException("Synthetic patch callback reached");
        for (String valid : Arrays.asList(null, "", version, "\"" + version + "\"", "W/\"" + version + "\"")) {
            assertSame(reached, assertThrows(IllegalStateException.class,
                    () -> service.patchFhirPatientInFacility(existing.getId(), FACILITY,
                            valid, patient -> { throw reached; })));
        }
        verify(repo, never()).save(any());
    }

    @Test void directUpdateRejectsConflictingFacilityBeforeLookupOrMutation() {
        var outbox = mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class);
        var scoped = new PatientService(repo, identifiers, demographics, null, outbox);
        var updates = new PatientAggregateEntity();
        updates.setFacilityId(new UUID(0, 303));
        updates.setFamilyName("Synthetic");
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> scoped.updatePatient(SURVIVOR, updates, null));
        verifyNoInteractions(repo, identifiers, demographics, outbox);
    }

    @Test void directUpdateAllowsMatchingOrOmittedFacilityWithoutChangingOwnership() {
        var outbox = mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class);
        var scoped = new PatientService(repo, identifiers, demographics, null, outbox);
        var existing = new PatientAggregateEntity();
        existing.setFacilityId(FACILITY);
        existing.setMrn("SYNTHETIC-UPDATE");
        existing.setFamilyName("Synthetic");
        existing.setGivenName("Fixture");
        existing.setBirthDate(java.time.LocalDate.of(2000, 1, 1));
        existing.setGender("MALE");
        existing.setActive(true);
        existing.setGoldenRecord(true);
        when(repo.findByIdAndFacilityId(existing.getId(), FACILITY)).thenReturn(Optional.of(existing));
        when(repo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var updates = new PatientAggregateEntity();
        updates.setFacilityId(FACILITY);
        updates.setActive(true);
        updates.setFamilyName("Updated");
        assertEquals("Updated", scoped.updatePatient(existing.getId(), updates, null).getFamilyName());
        updates.setFacilityId(null);
        updates.setFamilyName("Corrected");
        assertEquals("Corrected", scoped.updatePatient(existing.getId(), updates, null).getFamilyName());
        assertEquals(FACILITY, existing.getFacilityId());

        var events = org.mockito.ArgumentCaptor.forClass(
                com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity.class);
        verify(outbox, times(2)).save(events.capture());
        for (var event : events.getAllValues()) {
            assertEquals(FACILITY, event.getFacilityId());
            assertEquals(existing.getId(), event.getAggregateId());
            assertEquals("PatientUpdatedEvent", event.getEventType());
        }
        verify(repo, times(2)).save(existing);
        verify(repo, never()).findById(any());
    }

    @Test void registrationRejectsConflictingFacilityBeforeRepositoryAccess() {
        UUID foreign = new UUID(0, 999);
        var entity = new PatientAggregateEntity();
        entity.setFacilityId(foreign);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.createPatient(entity));
        assertEquals(foreign, entity.getFacilityId());
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.createFromFhirJson(foreign, "{}"));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.validateFhirPatient(null, foreign, true, null));
        verifyNoInteractions(repo, identifiers, demographics);
    }

    @Test void registrationAndBusinessValidationRequireTrustedFacilityBeforeRepositoryAccess() {
        FacilityContext.clear();
        var denied = org.springframework.security.access.AccessDeniedException.class;
        for (UUID requested : Arrays.asList(FACILITY, null)) {
            var entity = new PatientAggregateEntity();
            entity.setFacilityId(requested);
            assertThrows(denied, () -> service.createPatient(entity));
            assertEquals(requested, entity.getFacilityId());
            assertThrows(denied, () -> service.createFromFhirJson(requested, "{}"));
            assertThrows(denied, () -> service.validateFhirPatient(null, requested, true, null));
            assertThrows(denied, () -> service.validateFhirPatient(null, requested, false, ALIAS));
        }
        verifyNoInteractions(repo, identifiers, demographics);
    }

    @Test void registrationDefaultsToActiveFacilityBeforeDuplicateMrnCheck() {
        var entity = new PatientAggregateEntity();
        entity.setMrn("SYNTHETIC-MRN");
        entity.setFamilyName("Synthetic");
        entity.setGivenName("Fixture");
        entity.setBirthDate(java.time.LocalDate.of(2000, 1, 1));
        entity.setGender("male");
        var duplicate = patient(ALIAS, true, true, null);
        when(repo.findByFacilityIdAndMrn(FACILITY, "SYNTHETIC-MRN")).thenReturn(Optional.of(duplicate));

        assertThrows(IllegalStateException.class, () -> service.createPatient(entity));
        assertEquals(FACILITY, entity.getFacilityId());
        verify(repo).findByFacilityIdAndMrn(FACILITY, "SYNTHETIC-MRN");
        verify(repo, never()).save(any());
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void fhirValidationDefaultsToActiveFacilityBeforeDuplicateMrnCheck() {
        var incoming = new org.hl7.fhir.r4.model.Patient();
        incoming.addName().setFamily("Synthetic").addGiven("Fixture");
        incoming.setBirthDateElement(new org.hl7.fhir.r4.model.DateType("2000-01-01"));
        incoming.setGender(org.hl7.fhir.r4.model.Enumerations.AdministrativeGender.MALE);
        incoming.addIdentifier().setSystem("urn:opes:mrn").setValue("SYNTHETIC-MRN");
        var duplicate = patient(ALIAS, true, true, null);
        when(repo.findByFacilityIdAndMrn(FACILITY, "SYNTHETIC-MRN"))
                .thenReturn(Optional.of(duplicate));
        assertThrows(IllegalStateException.class,
                () -> service.validateFhirPatient(incoming, null, true, null));
        verify(repo).findByFacilityIdAndMrn(FACILITY, "SYNTHETIC-MRN");
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void searchesRequireTrustedFacilityBeforeAnyRepositoryAccess() {
        FacilityContext.clear();
        for (UUID requested : Arrays.asList(FACILITY, null)) {
            for (UUID id : Arrays.asList(ALIAS, null)) {
                var query = new PatientService.PatientSearchCriteria(id, requested, null,
                        null, null, null, null, null, null, null, null, 0, 20);
                assertThrows(org.springframework.security.access.AccessDeniedException.class,
                        () -> service.searchPatients(query));
                assertThrows(org.springframework.security.access.AccessDeniedException.class,
                        () -> service.searchFhirBundle(query));
            }
        }
        FacilityContext.setFacilityId(FACILITY);
        var foreign = new PatientService.PatientSearchCriteria(null, new UUID(0, 999), null,
                null, null, null, null, null, null, null, null, 0, 20);
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.searchPatients(foreign));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> service.searchFhirBundle(foreign));
        verifyNoInteractions(repo, identifiers, demographics);
    }

    @Test void omittedSearchFacilityUsesTrustedContextWithoutGlobalEnumeration() {
        var good = patient(SURVIVOR, true, true, null);
        when(repo.findByFacilityId(FACILITY)).thenReturn(List.of(good));
        var query = new PatientService.PatientSearchCriteria(null, null, null,
                null, null, null, null, null, null, null, null, 0, 20);
        assertEquals(List.of(good), service.searchPatients(query).patients());
        verify(repo).findByFacilityId(FACILITY);
        verify(repo, never()).findAll();
        verify(repo, never()).findById(any());
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void directPatientOperationsRequireTrustedContextBeforeRepositoryAccess() {
        FacilityContext.clear();
        var denied = org.springframework.security.access.AccessDeniedException.class;
        assertThrows(denied, () -> service.getPatientById(ALIAS));
        assertThrows(denied, () -> service.findPatientById(ALIAS));
        assertThrows(denied, () -> service.getFhirPatientById(ALIAS));
        assertThrows(denied, () -> service.updatePatient(ALIAS, new PatientAggregateEntity(), null));
        assertThrows(denied, () -> service.updateFromFhirJson(ALIAS, "{}", null));
        assertThrows(denied, () -> service.deactivatePatient(ALIAS));
        assertThrows(denied, () -> service.deletePatient(ALIAS));
        verifyNoInteractions(repo, identifiers, demographics);
    }

    @Test void idSearchHonorsOffsetWhileRetainingTotalAndSurvivorScope() {
        var alias = patient(ALIAS, false, false, SURVIVOR);
        var survivor = patient(SURVIVOR, true, true, null);
        when(repo.findByIdAndFacilityId(ALIAS, FACILITY)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(SURVIVOR, FACILITY)).thenReturn(Optional.of(survivor));
        for (int offset : List.of(0, 1, Integer.MAX_VALUE)) {
            var query = new PatientService.PatientSearchCriteria(ALIAS, FACILITY, null,
                    null, null, null, null, null, null, null, null, offset, 1);
            var result = service.searchPatients(query);
            assertEquals(1, result.total());
            assertEquals(offset, result.offset());
            assertEquals(1, result.count());
            assertEquals(offset == 0 ? List.of(survivor) : List.of(), result.patients());
            if (offset > 0) {
                var bundle = service.searchFhirBundle(query);
                assertEquals(1, bundle.getTotal());
                assertTrue(bundle.getEntry().isEmpty());
            }
        }
        verify(repo, never()).findById(any());
        verify(repo, never()).findAll();
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void sharedEmailSearchReturnsAllAuthorizedActiveMatches() {
        String email = "shared@example.invalid";
        var first = patient(ALIAS, true, true, null);
        var second = patient(SURVIVOR, true, true, null);
        var foreign = patient(new UUID(0, 901), true, true, null);
        var inactive = patient(new UUID(0, 902), false, true, null);
        when(first.getEmail()).thenReturn(email);
        when(second.getEmail()).thenReturn("SHARED@example.invalid");
        when(foreign.getEmail()).thenReturn(email);
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 999));
        when(inactive.getEmail()).thenReturn(email);
        when(repo.findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email))
                .thenReturn(List.of(second, foreign, inactive, first));
        var query = new PatientService.PatientSearchCriteria(null, null, null,
                null, null, null, null, null, null, email, true, 0, 20);
        var result = service.searchPatients(query);
        assertEquals(2, result.total());
        assertEquals(List.of(first, second), result.patients());
        verify(repo).findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email);
        verify(repo, never()).findByFacilityIdAndEmailIgnoreCase(any(), anyString());
        verify(repo, never()).findByFacilityId(any());
        verify(repo, never()).findAll();
        verify(repo, never()).findById(any());
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void phoneSearchIncludesPrimaryAndSecondaryMatchesWithinTrustedFacility() {
        String phone = "000000001";
        var primary = patient(ALIAS, true, true, null);
        var secondary = patient(SURVIVOR, true, true, null);
        var foreign = patient(new UUID(0, 901), true, true, null);
        var inactive = patient(new UUID(0, 902), false, true, null);
        when(primary.getPrimaryPhone()).thenReturn(phone);
        when(secondary.getSecondaryPhone()).thenReturn(phone);
        when(foreign.getSecondaryPhone()).thenReturn(phone);
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 999));
        when(inactive.getSecondaryPhone()).thenReturn(phone);
        when(repo.findByFacilityAndEitherPhone(FACILITY, phone))
                .thenReturn(List.of(secondary, foreign, inactive, primary));
        var query = new PatientService.PatientSearchCriteria(null, null, null,
                null, null, null, null, null, phone, null, true, 0, 20);
        var result = service.searchPatients(query);
        assertEquals(2, result.total());
        assertEquals(List.of(primary, secondary), result.patients());
        verify(repo).findByFacilityAndEitherPhone(FACILITY, phone);
        verify(repo, never()).findByFacilityIdAndPrimaryPhone(any(), anyString());
        verify(repo, never()).findByFacilityId(any());
        verify(repo, never()).findAll();
        verify(repo, never()).findById(any());
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void exactPhoneNoMatchDoesNotEnumerateFacilityForAnyActiveFilter() {
        String phone = "000000003";
        when(repo.findByFacilityAndEitherPhone(FACILITY, phone)).thenReturn(List.of());
        for (Boolean active : Arrays.asList(null, true, false)) {
            var query = new PatientService.PatientSearchCriteria(null, null, null,
                    null, null, null, null, null, " " + phone + " ", null, active, 0, 20);
            var result = service.searchPatients(query);
            assertEquals(0, result.total());
            assertTrue(result.patients().isEmpty());
        }
        verify(repo, times(3)).findByFacilityAndEitherPhone(FACILITY, phone);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void exactPhoneInactiveFilterUsesScopedQueryAndRechecksOwnership() {
        String phone = "000000004";
        var active = patient(ALIAS, true, true, null);
        var inactive = patient(SURVIVOR, false, true, null);
        var foreign = patient(new UUID(0, 903), false, true, null);
        when(active.getPrimaryPhone()).thenReturn(phone);
        when(inactive.getSecondaryPhone()).thenReturn(phone);
        when(foreign.getPrimaryPhone()).thenReturn(phone);
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 999));
        when(repo.findByFacilityAndEitherPhone(FACILITY, phone))
                .thenReturn(List.of(active, foreign, inactive));
        var query = new PatientService.PatientSearchCriteria(null, null, null,
                null, null, null, null, null, phone, null, false, 0, 20);
        var result = service.searchPatients(query);
        assertEquals(1, result.total());
        assertEquals(List.of(inactive), result.patients());
        verify(repo).findByFacilityAndEitherPhone(FACILITY, phone);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void exactEmailNoMatchDoesNotEnumerateFacilityForAnyActiveFilter() {
        String email = "missing@example.invalid";
        when(repo.findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email)).thenReturn(List.of());
        for (Boolean active : Arrays.asList(null, true, false)) {
            var query = new PatientService.PatientSearchCriteria(null, null, null,
                    null, null, null, null, null, null, " " + email + " ", active, 0, 20);
            var result = service.searchPatients(query);
            assertEquals(0, result.total());
            assertTrue(result.patients().isEmpty());
        }
        var combined = new PatientService.PatientSearchCriteria(null, null, null,
                null, null, null, null, null, "000000005", email, true, 0, 20);
        assertTrue(service.searchPatients(combined).patients().isEmpty());
        verify(repo, times(4)).findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void exactEmailInactiveFilterUsesScopedQueryAndRechecksOwnership() {
        String email = "inactive@example.invalid";
        var active = patient(ALIAS, true, true, null);
        var inactive = patient(SURVIVOR, false, true, null);
        var foreign = patient(new UUID(0, 904), false, true, null);
        when(active.getEmail()).thenReturn(email);
        when(inactive.getEmail()).thenReturn("INACTIVE@example.invalid");
        when(foreign.getEmail()).thenReturn(email);
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 999));
        when(repo.findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email))
                .thenReturn(List.of(active, foreign, inactive));
        var query = new PatientService.PatientSearchCriteria(null, null, null,
                null, null, null, null, null, null, email, false, 0, 20);
        var result = service.searchPatients(query);
        assertEquals(1, result.total());
        assertEquals(List.of(inactive), result.patients());
        verify(repo).findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void searchDeduplicatesByPatientIdentityAfterScopeAndFilterChecks() {
        String email = "shared@example.invalid";
        var first = patient(ALIAS, true, true, null);
        var duplicate = patient(ALIAS, true, true, null);
        var second = patient(SURVIVOR, true, true, null);
        var foreign = patient(ALIAS, true, true, null);
        var inactive = patient(ALIAS, false, true, null);
        for (var p : List.of(first, duplicate, second, foreign, inactive)) {
            when(p.getEmail()).thenReturn(email);
        }
        when(foreign.getFacilityId()).thenReturn(new UUID(0, 999));
        when(repo.findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email))
                .thenReturn(List.of(foreign, inactive, first, duplicate, second));
        for (int offset : List.of(0, 1, 2)) {
            var query = new PatientService.PatientSearchCriteria(null, null, null,
                    null, null, null, null, null, null, email, true, offset, 1);
            var result = service.searchPatients(query);
            assertEquals(2, result.total());
            assertEquals(offset == 0 ? List.of(first) : offset == 1 ? List.of(second) : List.of(),
                    result.patients());
        }
        verify(repo, times(3)).findAllByFacilityIdAndEmailIgnoreCase(FACILITY, email);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(identifiers, demographics);
    }

    @Test void equalNameSearchPagesUseStablePatientIdTieBreaker() {
        var first = patient(ALIAS, true, true, null);
        var second = patient(SURVIVOR, true, true, null);
        for (var p : List.of(first, second)) {
            when(p.getFamilyName()).thenReturn("Synthetic");
            when(p.getGivenName()).thenReturn("Fixture");
        }
        when(repo.findByFacilityId(FACILITY))
                .thenReturn(List.of(second, first), List.of(first, second));
        for (int offset : List.of(0, 1)) {
            var query = new PatientService.PatientSearchCriteria(null, FACILITY, null,
                    null, null, null, null, null, null, null, null, offset, 1);
            var result = service.searchPatients(query);
            assertEquals(2, result.total());
            assertEquals(List.of(offset == 0 ? first : second), result.patients());
        }
        verify(repo, never()).findAll();
        verify(repo, never()).findById(any());
        verifyNoInteractions(identifiers, demographics);
    }
}
