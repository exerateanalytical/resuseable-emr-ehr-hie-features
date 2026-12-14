/*
 * =============================================================================
 * Opes HealthCore SDK — Master Patient Index (MPI) Command & Merge Tests
 * Author / Architect : Jude Nshome — Opes Health Systems
 * =============================================================================
 */
package com.opeshealth.healthcore.mpi;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.*;
import com.opeshealth.healthcore.mpi.match.FellegiSunterMatcher;
import com.opeshealth.healthcore.mpi.service.MpiCommandService;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.*;
import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity;
import com.opeshealth.healthcore.security.crypto.PiiVaultCrypto;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link MpiCommandService} covering Golden Record registration,
 * encrypted identifier blind-index lookup, Fellegi-Sunter probabilistic duplicate
 * scoring, and reversible Golden Record merge/unmerge lifecycle.
 */
class MpiCommandServiceTest {

    private PatientRepository patientRepo;
    private PatientIdentifierRepository identifierRepo;
    private PatientDemographicsRepository demographicsRepo;
    private PatientPhoneticRepository phoneticRepo;
    private PatientMergeRepository mergeRepo;
    private OutboxRelayService.OutboxRepository outboxRepo;
    private ApplicationEventPublisher eventPublisher;
    private MpiCommandService service;
    private UUID facilityId;

    @BeforeEach
    void setUp() {
        patientRepo = mock(PatientRepository.class);
        identifierRepo = mock(PatientIdentifierRepository.class);
        demographicsRepo = mock(PatientDemographicsRepository.class);
        phoneticRepo = mock(PatientPhoneticRepository.class);
        mergeRepo = mock(PatientMergeRepository.class);
        outboxRepo = mock(OutboxRelayService.OutboxRepository.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        service = new MpiCommandService(
                patientRepo, identifierRepo, demographicsRepo, phoneticRepo, mergeRepo, outboxRepo, eventPublisher);
        facilityId = UUID.randomUUID();
    }

    @Test
    void registerPatientPersistsAggregateIdentifierDemographicsPhoneticIndexAndOutbox() {
        when(patientRepo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(identifierRepo.save(any(PatientIdentifierEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(demographicsRepo.save(any(PatientDemographicsEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(phoneticRepo.save(any(PatientPhoneticIndexEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        RegisterPatientCommand cmd = new RegisterPatientCommand(
                facilityId, "MRN-MPI-100", "Kamga", "Aline",
                LocalDate.of(1989, 3, 12), "female", "O+",
                "+237677001122", "fr", "urn:cm:cni", "CM-CNI-998877",
                "Douala", "Paul Kamga", "+237699001122");

        PatientAggregateEntity saved;
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            saved = service.registerPatient(cmd);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }

        assertEquals(facilityId, saved.getFacilityId());
        assertEquals("MRN-MPI-100", saved.getMrn());
        assertEquals("Kamga", saved.getFamilyName());
        assertTrue(saved.isGoldenRecord());
        verify(identifierRepo).save(any(PatientIdentifierEntity.class));
        verify(demographicsRepo).save(any(PatientDemographicsEntity.class));
        verify(phoneticRepo).save(any(PatientPhoneticIndexEntity.class));
        var event = org.mockito.ArgumentCaptor.forClass(TransactionalOutboxEntity.class);
        verify(outboxRepo).save(event.capture());
        assertEquals(facilityId, event.getValue().getFacilityId());
        assertEquals(saved.getId(), event.getValue().getAggregateId());
        assertEquals("PatientRegisteredEvent", event.getValue().getEventType());
    }

    @Test
    void generatedRegistrationMrnsUseRandomUuidRatherThanClockMilliseconds() {
        when(patientRepo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        var previous = FacilityContext.getFacilityId();
        var generated = new java.util.HashSet<String>();
        try {
            FacilityContext.setFacilityId(facilityId);
            for (String supplied : java.util.Arrays.asList(null, "", "   ", null)) {
                var cmd = new RegisterPatientCommand(
                        facilityId, supplied, "Synthetic", "Fixture", LocalDate.of(2000, 1, 1),
                        "unknown", null, null, "en", null, null, null, null, null);
                var saved = service.registerPatient(cmd);
                assertEquals(facilityId, saved.getFacilityId());
                assertTrue(saved.getMrn().startsWith("OPES-"));
                assertEquals(41, saved.getMrn().length());
                assertEquals(4, UUID.fromString(saved.getMrn().substring(5)).version());
                assertTrue(generated.add(saved.getMrn()));
            }
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void registrationOutboxSerializesExternalMrnAsOneJsonString() throws Exception {
        String mrn = "SYN-\"quoted\"\\path";
        when(patientRepo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        RegisterPatientCommand cmd = new RegisterPatientCommand(
                facilityId, mrn, "Synthetic", "Fixture", LocalDate.of(2000, 1, 1),
                "unknown", null, null, "en", null, null, null, null, null);
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            var saved = service.registerPatient(cmd);
            var event = org.mockito.ArgumentCaptor.forClass(TransactionalOutboxEntity.class);
            verify(outboxRepo).save(event.capture());
            var payload = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(event.getValue().getPayloadJson());
            assertEquals(2, payload.size());
            assertEquals(saved.getId().toString(), payload.get("patientId").asText());
            assertEquals(mrn, payload.get("mrn").asText());
            assertEquals(facilityId, event.getValue().getFacilityId());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void registrationRequiresMatchingFacilityBeforeAnyPersistenceOrEvent() {
        RegisterPatientCommand local = new RegisterPatientCommand(
                facilityId, "SYN-REG-001", "Synthetic", "Patient",
                LocalDate.of(2000, 1, 1), "unknown", null,
                null, "en", null, null, null, null, null);
        RegisterPatientCommand foreign = new RegisterPatientCommand(
                UUID.randomUUID(), "SYN-REG-002", "Synthetic", "Patient",
                LocalDate.of(2000, 1, 1), "unknown", null,
                null, "en", null, null, null, null, null);
        RegisterPatientCommand unscoped = new RegisterPatientCommand(
                null, "SYN-REG-003", "Synthetic", "Patient",
                LocalDate.of(2000, 1, 1), "unknown", null,
                null, "en", null, null, null, null, null);
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.clear();
            assertThrows(AccessDeniedException.class, () -> service.registerPatient(local));
            FacilityContext.setFacilityId(facilityId);
            assertThrows(AccessDeniedException.class, () -> service.registerPatient(foreign));
            assertThrows(AccessDeniedException.class, () -> service.registerPatient(unscoped));
            assertThrows(AccessDeniedException.class, () -> service.registerPatient(null));
            verifyNoInteractions(patientRepo, identifierRepo, demographicsRepo, phoneticRepo,
                    mergeRepo, outboxRepo, eventPublisher);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void findByEncryptedIdentifierResolvesSurvivingGoldenRecordAfterMerge() {
        PatientAggregateEntity mergedSource = new PatientAggregateEntity();
        mergedSource.setFacilityId(facilityId);
        mergedSource.setMrn("MRN-OLD");
        mergedSource.setGoldenRecord(false);
        mergedSource.setActive(false);

        PatientAggregateEntity survivor = new PatientAggregateEntity();
        survivor.setFacilityId(facilityId);
        survivor.setMrn("MRN-GOLDEN");
        survivor.setGoldenRecord(true);
        mergedSource.setSurvivingPatientId(survivor.getId());

        String expectedBlind = PiiVaultCrypto.blindIndex("CM-CNI-112233");
        when(identifierRepo.findPatientIdsByFacilityAndIdentifier(facilityId, "urn:cm:cni", expectedBlind))
                .thenReturn(List.of(mergedSource.getId()));
        when(patientRepo.findByIdAndFacilityId(mergedSource.getId(), facilityId)).thenReturn(Optional.of(mergedSource));
        when(patientRepo.findByIdAndFacilityId(survivor.getId(), facilityId)).thenReturn(Optional.of(survivor));

        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            Optional<PatientAggregateEntity> found = service.findByEncryptedIdentifier("urn:cm:cni", "CM-CNI-112233");

            assertTrue(found.isPresent());
            assertEquals(survivor.getId(), found.get().getId());
            assertEquals("MRN-GOLDEN", found.get().getMrn());
            verify(identifierRepo, never()).findByIdentifierSystemAndBlindIndex(anyString(), anyString());
            verify(patientRepo, never()).findById(any());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void encryptedIdentifierRequiresFacilityBeforeLookup() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.clear();
            assertThrows(SecurityException.class,
                    () -> service.findByEncryptedIdentifier("urn:synthetic", "TEST-ID"));
            verifyNoInteractions(identifierRepo, patientRepo);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void encryptedIdentifierRejectsAmbiguityAndForeignHydration() {
        String blind = PiiVaultCrypto.blindIndex("TEST-ID");
        var foreign = new PatientAggregateEntity();
        foreign.setFacilityId(UUID.randomUUID());
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            when(identifierRepo.findPatientIdsByFacilityAndIdentifier(facilityId, "urn:synthetic", blind))
                    .thenReturn(List.of(foreign.getId(), UUID.randomUUID()))
                    .thenReturn(List.of(foreign.getId()));
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "TEST-ID").isEmpty());
            verifyNoInteractions(patientRepo);
            when(patientRepo.findByIdAndFacilityId(foreign.getId(), facilityId)).thenReturn(Optional.of(foreign));
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "TEST-ID").isEmpty());
            verify(patientRepo, never()).findById(any());
            verify(identifierRepo, never()).findByIdentifierSystemAndBlindIndex(anyString(), anyString());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void encryptedIdentifierRejectsForeignOrMissingSurvivor() {
        String blind = PiiVaultCrypto.blindIndex("TEST-ID");
        var source = new PatientAggregateEntity();
        source.setFacilityId(facilityId);
        source.setGoldenRecord(false);
        source.setActive(false);
        var foreign = new PatientAggregateEntity();
        foreign.setFacilityId(UUID.randomUUID());
        source.setSurvivingPatientId(foreign.getId());
        when(identifierRepo.findPatientIdsByFacilityAndIdentifier(facilityId, "urn:synthetic", blind))
                .thenReturn(List.of(source.getId()));
        when(patientRepo.findByIdAndFacilityId(source.getId(), facilityId)).thenReturn(Optional.of(source));
        when(patientRepo.findByIdAndFacilityId(foreign.getId(), facilityId))
                .thenReturn(Optional.empty()).thenReturn(Optional.of(foreign));
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "TEST-ID").isEmpty());
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "TEST-ID").isEmpty());
            verify(patientRepo, never()).findById(any());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void activeAliasCannotRedirectEncryptedIdentifierOrPersistedResolution() {
        String system = "urn:synthetic";
        String value = "SYNTHETIC-ACTIVE-ALIAS";
        var source = new PatientAggregateEntity();
        source.setFacilityId(facilityId);
        source.setGoldenRecord(false);
        source.setActive(true);
        var survivor = new PatientAggregateEntity();
        survivor.setFacilityId(facilityId);
        source.setSurvivingPatientId(survivor.getId());
        when(identifierRepo.findPatientIdsByFacilityAndIdentifier(
                facilityId, system, PiiVaultCrypto.blindIndex(value)))
                .thenReturn(List.of(source.getId()));
        when(patientRepo.findByIdAndFacilityId(source.getId(), facilityId))
                .thenReturn(Optional.of(source));
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            assertTrue(service.findByEncryptedIdentifier(system, value).isEmpty());
            assertThrows(IllegalStateException.class, () -> service.resolveSurviving(source));
            verify(patientRepo, never()).findByIdAndFacilityId(survivor.getId(), facilityId);
            verify(patientRepo, never()).findById(any());
            verifyNoInteractions(mergeRepo, outboxRepo, eventPublisher);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void encryptedIdentifierRejectsMalformedAliasesAndIneligibleSurvivors() {
        String blind = PiiVaultCrypto.blindIndex("SYNTHETIC-IDENTIFIER");
        var source = new PatientAggregateEntity();
        source.setFacilityId(facilityId);
        var survivor = new PatientAggregateEntity();
        survivor.setFacilityId(facilityId);
        when(identifierRepo.findPatientIdsByFacilityAndIdentifier(facilityId, "urn:synthetic", blind))
                .thenReturn(List.of(source.getId()));
        when(patientRepo.findByIdAndFacilityId(source.getId(), facilityId)).thenReturn(Optional.of(source));
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            source.setActive(false);
            assertSame(source, service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").orElseThrow());
            source.setSurvivingPatientId(survivor.getId());
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").isEmpty());
            source.setGoldenRecord(false);
            source.setSurvivingPatientId(null);
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").isEmpty());
            source.setSurvivingPatientId(source.getId());
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").isEmpty());
            verify(patientRepo, never()).findByIdAndFacilityId(survivor.getId(), facilityId);

            source.setSurvivingPatientId(survivor.getId());
            when(patientRepo.findByIdAndFacilityId(survivor.getId(), facilityId)).thenReturn(Optional.of(survivor));
            survivor.setActive(false);
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").isEmpty());
            survivor.setActive(true);
            survivor.setGoldenRecord(false);
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").isEmpty());
            survivor.setGoldenRecord(true);
            survivor.setSurvivingPatientId(source.getId());
            assertTrue(service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").isEmpty());
            survivor.setSurvivingPatientId(null);
            assertSame(survivor, service.findByEncryptedIdentifier("urn:synthetic", "SYNTHETIC-IDENTIFIER").orElseThrow());
            verify(patientRepo, never()).findById(any());
            verify(identifierRepo, never()).findByIdentifierSystemAndBlindIndex(anyString(), anyString());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void findProbabilisticMatchesReturnsHighConfidenceGoldenDuplicate() {
        PatientAggregateEntity existing = new PatientAggregateEntity();
        existing.setFacilityId(facilityId);
        existing.setFamilyName("Mbappe");
        existing.setGivenName("Jean");
        existing.setBirthDate(LocalDate.of(1990, 4, 15));
        existing.setGender("male");
        existing.setPrimaryPhone("+237670112233");
        existing.setGoldenRecord(true);

        PatientPhoneticIndexEntity block = new PatientPhoneticIndexEntity();
        block.setPatientId(existing.getId());
        block.setFamilyMetaphone(FellegiSunterMatcher.phoneticKey("Mbappe"));
        block.setGivenMetaphone(FellegiSunterMatcher.phoneticKey("Jean"));
        block.setBirthYear(1990);

        existing.setActive(true);
        when(phoneticRepo.findByFacilityAndFamilyMetaphoneAndBirthYearBetween(
                facilityId, FellegiSunterMatcher.phoneticKey("Mbappe"), 1988, 1992))
                .thenReturn(List.of(block));
        var foreign = new PatientAggregateEntity();
        foreign.setFacilityId(UUID.randomUUID());
        foreign.setActive(true);
        foreign.setGoldenRecord(true);
        foreign.setFamilyName(existing.getFamilyName());
        foreign.setGivenName(existing.getGivenName());
        foreign.setBirthDate(existing.getBirthDate());
        foreign.setGender(existing.getGender());
        foreign.setPrimaryPhone(existing.getPrimaryPhone());
        assertTrue(FellegiSunterMatcher.score(existing.getFamilyName(), existing.getGivenName(),
                existing.getBirthDate(), existing.getGender(), existing.getPrimaryPhone(), foreign) >= 0.88);
        when(patientRepo.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(
                facilityId, List.of(existing.getId()))).thenReturn(List.of(existing, foreign));

        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            List<FellegiSunterMatcher.MatchCandidate> matches = service.findProbabilisticMatches(
                    "Mbappe", "Jean", LocalDate.of(1990, 4, 15), "male", "+237670112233");
            assertEquals(1, matches.size());
            assertEquals(existing.getId(), matches.getFirst().candidate().getId());
            assertTrue(matches.getFirst().score() >= 0.85);
            verify(phoneticRepo, never()).findByFamilyMetaphoneAndBirthYearBetween(anyString(), anyInt(), anyInt());
            verify(patientRepo, never()).findByIdIn(anyCollection());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void probabilisticMatchesRejectGoldenRecordsWithSurvivorPointers() {
        var candidate = new PatientAggregateEntity();
        candidate.setFacilityId(facilityId);
        candidate.setActive(true);
        candidate.setGoldenRecord(true);
        candidate.setFamilyName("Synthetic");
        candidate.setGivenName("Example");
        candidate.setBirthDate(LocalDate.of(1990, 1, 1));
        candidate.setGender("female");
        candidate.setPrimaryPhone("000000000");
        var block = new PatientPhoneticIndexEntity();
        block.setPatientId(candidate.getId());
        when(phoneticRepo.findByFacilityAndFamilyMetaphoneAndBirthYearBetween(
                facilityId, FellegiSunterMatcher.phoneticKey("Synthetic"), 1988, 1992))
                .thenReturn(List.of(block));
        when(patientRepo.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(
                facilityId, List.of(candidate.getId()))).thenReturn(List.of(candidate));

        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            var matches = service.findProbabilisticMatches("Synthetic", "Example",
                    candidate.getBirthDate(), "female", "000000000");
            assertEquals(1, matches.size());
            assertEquals(candidate.getId(), matches.getFirst().candidate().getId());
            assertTrue(matches.getFirst().score() >= 0.88);
            candidate.setSurvivingPatientId(UUID.randomUUID());
            assertTrue(service.findProbabilisticMatches("Synthetic", "Example",
                    candidate.getBirthDate(), "female", "000000000").isEmpty());
            candidate.setSurvivingPatientId(candidate.getId());
            assertTrue(service.findProbabilisticMatches("Synthetic", "Example",
                    candidate.getBirthDate(), "female", "000000000").isEmpty());
            verify(patientRepo, never()).findByIdIn(anyCollection());
            verify(patientRepo, never()).findById(any());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void fuzzyFallbackRejectsGoldenRecordsWithSurvivorPointers() {
        var patient = new PatientAggregateEntity();
        patient.setFacilityId(facilityId);
        patient.setFamilyName("Synthetic");
        patient.setGivenName("Example");
        patient.setMrn("SYN-001");
        patient.setActive(true);
        patient.setGoldenRecord(true);
        when(patientRepo.findByFacilityIdAndActiveTrueOrderByUpdatedAtDesc(facilityId))
                .thenReturn(List.of(patient));
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            assertEquals(List.of(patient), service.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10));
            patient.setSurvivingPatientId(UUID.randomUUID());
            assertTrue(service.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10).isEmpty());
            patient.setSurvivingPatientId(patient.getId());
            assertTrue(service.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10).isEmpty());
            verify(patientRepo, never()).findAll();
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void fuzzyPostgresHydrationRechecksSurvivorPointers() throws Exception {
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var ds = mock(javax.sql.DataSource.class);
        var conn = mock(java.sql.Connection.class);
        var meta = mock(java.sql.DatabaseMetaData.class);
        when(jdbc.getDataSource()).thenReturn(ds);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        var patient = new PatientAggregateEntity();
        patient.setFacilityId(facilityId);
        patient.setActive(true);
        patient.setGoldenRecord(true);
        when(jdbc.queryForList(anyString(), eq(UUID.class), eq(facilityId),
                eq("Synthetic"), eq("Synthetic"), eq("%Synthetic%"), eq("%Synthetic%"),
                eq("%Synthetic%"), eq("Synthetic"), eq("Synthetic"), eq(10)))
                .thenReturn(List.of(patient.getId()));
        when(patientRepo.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(
                facilityId, List.of(patient.getId()))).thenReturn(List.of(patient));
        var scoped = new MpiCommandService(patientRepo, identifierRepo, demographicsRepo,
                phoneticRepo, mergeRepo, outboxRepo, eventPublisher, jdbc);
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            assertEquals(List.of(patient), scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10));
            patient.setSurvivingPatientId(UUID.randomUUID());
            assertTrue(scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10).isEmpty());
            patient.setSurvivingPatientId(patient.getId());
            assertTrue(scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10).isEmpty());
            verify(jdbc, times(3)).queryForList(contains("surviving_patient_id IS NULL"), eq(UUID.class),
                    eq(facilityId), eq("Synthetic"), eq("Synthetic"), eq("%Synthetic%"),
                    eq("%Synthetic%"), eq("%Synthetic%"), eq("Synthetic"), eq("Synthetic"), eq(10));
            verify(patientRepo, never()).findByFacilityIdAndActiveTrueOrderByUpdatedAtDesc(any());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void fuzzyPostgresQueryAndHydrationFailuresDoNotTriggerPortableScan() throws Exception {
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var ds = mock(javax.sql.DataSource.class);
        var conn = mock(java.sql.Connection.class);
        var meta = mock(java.sql.DatabaseMetaData.class);
        when(jdbc.getDataSource()).thenReturn(ds);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        UUID patientId = UUID.randomUUID();
        var queryFailure = new org.springframework.dao.DataAccessResourceFailureException("synthetic database failure");
        var hydrationFailure = new AccessDeniedException("synthetic authorization failure");
        when(jdbc.queryForList(anyString(), eq(UUID.class), eq(facilityId),
                eq("Synthetic"), eq("Synthetic"), eq("%Synthetic%"), eq("%Synthetic%"),
                eq("%Synthetic%"), eq("Synthetic"), eq("Synthetic"), eq(10)))
                .thenThrow(queryFailure).thenReturn(List.of(patientId));
        when(patientRepo.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(
                facilityId, List.of(patientId))).thenThrow(hydrationFailure);
        var scoped = new MpiCommandService(patientRepo, identifierRepo, demographicsRepo,
                phoneticRepo, mergeRepo, outboxRepo, eventPublisher, jdbc);
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            assertSame(queryFailure, assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                    () -> scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10)));
            verifyNoInteractions(patientRepo);
            assertSame(hydrationFailure, assertThrows(AccessDeniedException.class,
                    () -> scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10)));
            verify(patientRepo).findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(
                    facilityId, List.of(patientId));
            verifyNoMoreInteractions(patientRepo);
            verifyNoInteractions(identifierRepo, demographicsRepo, phoneticRepo, mergeRepo, outboxRepo, eventPublisher);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void fuzzyDatabaseMetadataFailuresDoNotTriggerPortableScan() throws Exception {
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var ds = mock(javax.sql.DataSource.class);
        var conn = mock(java.sql.Connection.class);
        var meta = mock(java.sql.DatabaseMetaData.class);
        var failure = new java.sql.SQLException("synthetic metadata failure");
        var scoped = new MpiCommandService(patientRepo, identifierRepo, demographicsRepo,
                phoneticRepo, mergeRepo, outboxRepo, eventPublisher, jdbc);
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                    () -> scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10));
            when(jdbc.getDataSource()).thenReturn(ds);
            when(ds.getConnection()).thenThrow(failure).thenReturn(conn);
            assertSame(failure, assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                    () -> scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10)).getCause());
            when(conn.getMetaData()).thenReturn(meta);
            when(meta.getDatabaseProductName()).thenThrow(failure).thenReturn(null, " ");
            assertSame(failure, assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                    () -> scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10)).getCause());
            assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                    () -> scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10));
            assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                    () -> scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10));
            verify(conn, times(3)).close();
            verifyNoInteractions(patientRepo, identifierRepo, demographicsRepo, phoneticRepo,
                    mergeRepo, outboxRepo, eventPublisher);
            verify(jdbc, times(5)).getDataSource();
            verifyNoMoreInteractions(jdbc);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void fuzzyKnownNonPostgresDatabaseRetainsScopedPortableSearch() throws Exception {
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var ds = mock(javax.sql.DataSource.class);
        var conn = mock(java.sql.Connection.class);
        var meta = mock(java.sql.DatabaseMetaData.class);
        when(jdbc.getDataSource()).thenReturn(ds);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("H2");
        when(patientRepo.findByFacilityIdAndActiveTrueOrderByUpdatedAtDesc(facilityId)).thenReturn(List.of());
        var scoped = new MpiCommandService(patientRepo, identifierRepo, demographicsRepo,
                phoneticRepo, mergeRepo, outboxRepo, eventPublisher, jdbc);
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            assertTrue(scoped.findByFacilityAndFuzzyName(facilityId, "Synthetic", 10).isEmpty());
            verify(patientRepo).findByFacilityIdAndActiveTrueOrderByUpdatedAtDesc(facilityId);
            verifyNoMoreInteractions(patientRepo);
            verify(jdbc).getDataSource();
            verifyNoMoreInteractions(jdbc);
            verify(conn).close();
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void legacyProbabilisticMatchWithoutFacilityFailsBeforeRepositoryAccess() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.clear();
            assertThrows(SecurityException.class, () -> service.findProbabilisticMatches(
                    "Synthetic", "Example", LocalDate.of(1990, 1, 1), "female", null));
            verifyNoInteractions(phoneticRepo, patientRepo);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void resolveSurvivingRejectsMissingAndForeignScopeBeforeLookup() {
        var local = new PatientAggregateEntity();
        local.setFacilityId(facilityId);
        var foreign = new PatientAggregateEntity();
        foreign.setFacilityId(UUID.randomUUID());
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.clear();
            assertThrows(SecurityException.class, () -> service.resolveSurviving(local));
            FacilityContext.setFacilityId(facilityId);
            assertThrows(SecurityException.class, () -> service.resolveSurviving(foreign));
            assertThrows(SecurityException.class, () -> service.resolveSurviving(null));
            verifyNoInteractions(patientRepo);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void resolveSurvivingUsesPersistedSourceAndScopedEligibleSurvivor() {
        var source = new PatientAggregateEntity();
        source.setFacilityId(facilityId);
        source.setGoldenRecord(false);
        source.setActive(false);
        var survivor = new PatientAggregateEntity();
        survivor.setFacilityId(facilityId);
        survivor.setGoldenRecord(true);
        survivor.setActive(true);
        source.setSurvivingPatientId(survivor.getId());
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            when(patientRepo.findByIdAndFacilityId(source.getId(), facilityId))
                    .thenReturn(Optional.of(source));
            when(patientRepo.findByIdAndFacilityId(survivor.getId(), facilityId))
                    .thenReturn(Optional.of(survivor));
            assertSame(survivor, service.resolveSurviving(source));
            // A stale caller pointer must not override the persisted pointer.
            var supplied = mock(PatientAggregateEntity.class);
            when(supplied.getId()).thenReturn(source.getId());
            when(supplied.getFacilityId()).thenReturn(facilityId);
            assertSame(survivor, service.resolveSurviving(supplied));
            verify(supplied, never()).getSurvivingPatientId();
            assertSame(survivor, service.resolveSurviving(survivor));
            verify(patientRepo, never()).findById(any());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void resolveSurvivingRejectsInvalidMissingOrForeignRecords() {
        var source = new PatientAggregateEntity();
        source.setFacilityId(facilityId);
        source.setGoldenRecord(false);
        source.setActive(false);
        var survivor = new PatientAggregateEntity();
        survivor.setFacilityId(facilityId);
        survivor.setGoldenRecord(true);
        survivor.setActive(true);
        source.setSurvivingPatientId(survivor.getId());
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityId);
            when(patientRepo.findByIdAndFacilityId(source.getId(), facilityId))
                    .thenReturn(Optional.empty());
            assertThrows(java.util.NoSuchElementException.class, () -> service.resolveSurviving(source));
            when(patientRepo.findByIdAndFacilityId(source.getId(), facilityId))
                    .thenReturn(Optional.of(source));
            when(patientRepo.findByIdAndFacilityId(survivor.getId(), facilityId))
                    .thenReturn(Optional.empty());
            assertThrows(java.util.NoSuchElementException.class, () -> service.resolveSurviving(source));
            survivor.setFacilityId(UUID.randomUUID());
            when(patientRepo.findByIdAndFacilityId(survivor.getId(), facilityId))
                    .thenReturn(Optional.of(survivor));
            assertThrows(java.util.NoSuchElementException.class, () -> service.resolveSurviving(source));
            survivor.setFacilityId(facilityId);
            survivor.setActive(false);
            assertThrows(IllegalStateException.class, () -> service.resolveSurviving(source));
            survivor.setActive(true);
            survivor.setSurvivingPatientId(UUID.randomUUID());
            assertThrows(IllegalStateException.class, () -> service.resolveSurviving(source));
            source.setSurvivingPatientId(source.getId());
            assertThrows(IllegalStateException.class, () -> service.resolveSurviving(source));
            source.setSurvivingPatientId(null);
            assertThrows(IllegalStateException.class, () -> service.resolveSurviving(source));
            verify(patientRepo, never()).findById(any());
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    private static void authenticate(String actor, String permission) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null,
                        List.of(new SimpleGrantedAuthority(permission))));
    }

    @Test
    void legacyMergeAndUnmergeRejectUnauthorizedCallersBeforeRepositoryAccess() {
        UUID source = UUID.randomUUID(), survivor = UUID.randomUUID(), history = UUID.randomUUID();
        var previousFacility = FacilityContext.getFacilityId();
        var previousSecurity = SecurityContextHolder.getContext();
        try {
            FacilityContext.clear();
            SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
            assertThrows(SecurityException.class,
                    () -> service.mergePatients(facilityId, source, survivor, "synthetic-actor", "test"));
            assertThrows(SecurityException.class,
                    () -> service.unmergePatients(history, "synthetic-actor", "test"));
            FacilityContext.setFacilityId(facilityId);
            assertThrows(AccessDeniedException.class,
                    () -> service.mergePatients(facilityId, source, survivor, "synthetic-actor", "test"));
            assertThrows(AccessDeniedException.class,
                    () -> service.unmergePatients(history, "synthetic-actor", "test"));
            authenticate("synthetic-actor", "PERM_patient:read");
            assertThrows(AccessDeniedException.class,
                    () -> service.mergePatients(facilityId, source, survivor, "synthetic-actor", "test"));
            assertThrows(AccessDeniedException.class,
                    () -> service.unmergePatients(history, "synthetic-actor", "test"));
            authenticate("synthetic-actor", "PERM_patient:write");
            assertThrows(SecurityException.class,
                    () -> service.mergePatients(UUID.randomUUID(), source, survivor, "synthetic-actor", "test"));
            assertThrows(AccessDeniedException.class,
                    () -> service.mergePatients(facilityId, source, survivor, "spoofed", "test"));
            assertThrows(AccessDeniedException.class,
                    () -> service.unmergePatients(history, "spoofed", "test"));
            verifyNoInteractions(patientRepo, mergeRepo, outboxRepo, eventPublisher);
        } finally {
            FacilityContext.clear();
            previousFacility.ifPresent(FacilityContext::setFacilityId);
            SecurityContextHolder.setContext(previousSecurity);
        }
    }

    @Test
    void mergeAndUnmergeLifecycleUpdatesGoldenPointersAndPublishesEvents() {
        PatientAggregateEntity source = new PatientAggregateEntity();
        source.setFacilityId(facilityId);
        source.setMrn("MRN-DUP");
        source.setFamilyName("Tchoumi");
        source.setGivenName("Luc");
        source.setBirthDate(LocalDate.of(1985, 1, 10));
        source.setGender("male");

        PatientAggregateEntity survivor = new PatientAggregateEntity();
        survivor.setFacilityId(facilityId);
        survivor.setMrn("MRN-GOLD");
        survivor.setFamilyName("Tchoumi");
        survivor.setGivenName("Luc");
        survivor.setBirthDate(LocalDate.of(1985, 1, 10));
        survivor.setGender("male");

        when(patientRepo.findByIdAndFacilityId(source.getId(), facilityId)).thenReturn(Optional.of(source));
        when(patientRepo.findByIdAndFacilityId(survivor.getId(), facilityId)).thenReturn(Optional.of(survivor));
        when(patientRepo.save(any(PatientAggregateEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(mergeRepo.save(any(PatientMergeHistoryEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        var previousFacility = FacilityContext.getFacilityId();
        var previousSecurity = SecurityContextHolder.getContext();
        try {
            FacilityContext.setFacilityId(facilityId);
            SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
            authenticate("him-officer-1", "PERM_patient:write");
            assertThrows(IllegalArgumentException.class, () ->
                    service.mergePatients(facilityId, source.getId(), source.getId(), "him-officer-1", "invalid"));

            PatientMergeHistoryEntity history = service.mergePatients(
                    facilityId, source.getId(), survivor.getId(), "him-officer-1", "Confirmed duplicate CNI");

            assertFalse(source.isGoldenRecord());
            assertFalse(source.isActive());
            assertEquals(survivor.getId(), source.getSurvivingPatientId());
            verify(eventPublisher).publishEvent(any(PatientMergedApplicationEvent.class));

            when(mergeRepo.findByIdAndFacilityId(history.getId(), facilityId)).thenReturn(Optional.of(history));
            authenticate("him-supervisor-1", "PERM_patient:write");
            PatientMergeHistoryEntity reversed = service.unmergePatients(
                    history.getId(), "him-supervisor-1", "Twins mistakenly merged");

            assertTrue(reversed.isReversed());
            assertTrue(source.isGoldenRecord());
            assertTrue(source.isActive());
            assertNull(source.getSurvivingPatientId());
            verify(eventPublisher).publishEvent(any(PatientUnmergedApplicationEvent.class));
            var events = org.mockito.ArgumentCaptor.forClass(TransactionalOutboxEntity.class);
            verify(outboxRepo, times(2)).save(events.capture());
            assertEquals(List.of("PatientMergedEvent", "PatientUnmergedEvent"),
                    events.getAllValues().stream().map(TransactionalOutboxEntity::getEventType).toList());
            assertEquals(List.of(survivor.getId(), source.getId()),
                    events.getAllValues().stream().map(TransactionalOutboxEntity::getAggregateId).toList());
            assertTrue(events.getAllValues().stream()
                    .allMatch(event -> facilityId.equals(event.getFacilityId())));

            assertThrows(IllegalStateException.class, () ->
                    service.unmergePatients(history.getId(), "him-supervisor-1", "Duplicate reversal"));
            verify(patientRepo, never()).findById(any());
            verify(mergeRepo, never()).findById(any());
        } finally {
            FacilityContext.clear();
            previousFacility.ifPresent(FacilityContext::setFacilityId);
            SecurityContextHolder.setContext(previousSecurity);
        }
    }
}
