package com.opeshealth.healthcore.ops;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.*;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HospitalOpsServiceTest {

    private BloodDonorRepository donorRepo;
    private BloodUnitRepository unitRepo;
    private TransfusionReactionRepository reactionRepo;
    private SurgicalScheduleRepository surgeryRepo;
    private AnesthesiaPacuRepository pacuRepo;
    private CrvsRepository crvsRepo;
    private HospitalOpsService service;
    private UUID facility;

    @AfterEach
    void clearScope() { FacilityContext.clear(); }

    @BeforeEach
    void setUp() {
        facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        donorRepo = mock(BloodDonorRepository.class);
        unitRepo = mock(BloodUnitRepository.class);
        reactionRepo = mock(TransfusionReactionRepository.class);
        surgeryRepo = mock(SurgicalScheduleRepository.class);
        pacuRepo = mock(AnesthesiaPacuRepository.class);
        crvsRepo = mock(CrvsRepository.class);
        when(donorRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(unitRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(reactionRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(surgeryRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(pacuRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new HospitalOpsService(
                unitRepo, donorRepo, reactionRepo, surgeryRepo, pacuRepo,
                mock(TelemedicineRepository.class), mock(ColdChainRepository.class),
                mock(BiomedMaintenanceRepository.class), crvsRepo,
                mock(CredentialRepository.class), mock(WorkforceRosterRepository.class),
                mock(com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository.class));
    }

    @Test
    void enforcesTwoPersonBedsideVerificationForBloodIssueAndWhoGateForSurgery() {
        BloodComponentUnitEntity unit = new BloodComponentUnitEntity();
        unit.setStatus("AVAILABLE");
        unit.setExpiryDate(java.time.LocalDate.now().plusDays(1));
        when(unitRepo.findById(unit.getId())).thenReturn(Optional.of(unit));

        SecurityException sameVerifier = assertThrows(SecurityException.class, () ->
                service.verifyAndIssueBloodUnit(unit.getId(), UUID.randomUUID(), "rn.1", "rn.1"));
        assertTrue(sameVerifier.getMessage().contains("2 distinct clinical verifiers"));
        verify(unitRepo, never()).save(any());
        unit.setExpiryDate(java.time.LocalDate.now().minusDays(1));
        assertThrows(IllegalStateException.class, () ->
                service.verifyAndIssueBloodUnit(unit.getId(), UUID.randomUUID(), "rn.1", "rn.2"));
        verify(unitRepo, never()).save(any());
        unit.setExpiryDate(java.time.LocalDate.now().plusDays(1));

        BloodComponentUnitEntity issued = service.verifyAndIssueBloodUnit(
                unit.getId(), UUID.randomUUID(), "rn.1", "rn.2");
        assertEquals("ISSUED", issued.getStatus());

        SurgicalScheduleEntity sched = new SurgicalScheduleEntity();
        sched.setFacilityId(facility);
        sched.setWhoChecklistCompleted(false);
        when(surgeryRepo.findByIdAndFacilityId(sched.getId(), facility)).thenReturn(Optional.of(sched));
        assertThrows(IllegalStateException.class, () -> service.completeSurgeryWithWhoGate(sched.getId(), "UDI-001"));

        verify(surgeryRepo, never()).save(any());
        sched.setWhoChecklistCompleted(true);
        SurgicalScheduleEntity done = service.completeSurgeryWithWhoGate(sched.getId(), "UDI-001");
        assertEquals("COMPLETED", done.getStatus());
    }

    @Test
    void legacySurgicalCompletionRejectsMissingFacilityBeforeLookup() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class,
                () -> service.completeSurgeryWithWhoGate(UUID.randomUUID(), "UDI-TEST"));
        verify(surgeryRepo, never()).findById(any());
        verify(surgeryRepo, never()).findByIdAndFacilityId(any(), any());
        verify(surgeryRepo, never()).save(any());
    }

    @Test
    void legacySurgicalCompletionRejectsForeignScheduleWithoutUnscopedLookup() {
        UUID id = UUID.randomUUID();
        when(surgeryRepo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.empty());
        assertThrows(NoSuchElementException.class,
                () -> service.completeSurgeryWithWhoGate(id, "UDI-TEST"));
        verify(surgeryRepo).findByIdAndFacilityId(id, facility);
        verify(surgeryRepo, never()).findById(any());
        verify(surgeryRepo, never()).save(any());
    }

    @Test
    void legacySurgicalCompletionRejectsUnexpectedRepositoryScopeMismatch() {
        SurgicalScheduleEntity foreign = new SurgicalScheduleEntity();
        foreign.setFacilityId(UUID.randomUUID());
        foreign.setWhoChecklistCompleted(true);
        when(surgeryRepo.findByIdAndFacilityId(foreign.getId(), facility)).thenReturn(Optional.of(foreign));
        assertThrows(AccessDeniedException.class,
                () -> service.completeSurgeryWithWhoGate(foreign.getId(), "UDI-TEST"));
        assertEquals("SCHEDULED", foreign.getStatus());
        assertNull(foreign.getImplantUdi());
        verify(surgeryRepo, never()).save(any());
    }

    @Test
    void legacyMortuaryReleaseFailsClosedWithoutLookingUpOrMutatingRecords() {
        UUID id = UUID.randomUUID();
        assertThrows(AccessDeniedException.class,
                () -> service.releaseMortuaryBody(id, "Synthetic recipient"));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class,
                () -> service.releaseMortuaryBody(id, "Synthetic recipient"));
        verifyNoInteractions(crvsRepo);
    }

    @Test
    void legacyRawCrvsWriteCannotAssertCustodyReleaseOrCertificate() {
        CrvsMortuaryController controller = new CrvsMortuaryController(service, crvsRepo);
        CrvsBirthDeathEntity forged = new CrvsBirthDeathEntity();
        forged.setFacilityId(facility);
        forged.setEventType("DEATH");
        forged.setCertificateNumber("SYNTHETIC-UNVERIFIED");
        forged.setMortuaryCustodyStatus("RELEASED");
        forged.setReleasedToNextOfKin("Synthetic recipient");
        assertThrows(AccessDeniedException.class, () -> controller.recordCrvs(forged));
        forged.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> controller.recordCrvs(forged));
        assertThrows(AccessDeniedException.class,
                () -> controller.releaseMortuary(forged.getId(), "Synthetic recipient"));
        verifyNoInteractions(crvsRepo);
    }

    @Test
    void legacyRawSurgicalSchedulingCannotForgeChecklistOrCrossFacility() {
        SurgeryOtController controller = new SurgeryOtController(service, surgeryRepo);
        SurgicalScheduleEntity forged = new SurgicalScheduleEntity();
        forged.setFacilityId(facility);
        forged.setPatientId(UUID.randomUUID());
        forged.setWhoChecklistCompleted(true);
        forged.setStatus("COMPLETED");
        forged.setImplantUdi("SYNTHETIC-UDI");
        assertThrows(AccessDeniedException.class, () -> controller.scheduleSurgery(forged));
        forged.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> controller.scheduleSurgery(forged));
        SurgicalScheduleEntity ordinary = new SurgicalScheduleEntity();
        ordinary.setFacilityId(facility);
        assertThrows(AccessDeniedException.class, () -> controller.scheduleSurgery(ordinary));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> controller.scheduleSurgery(ordinary));
        verifyNoInteractions(surgeryRepo);
    }

    private AnesthesiaPacuLogEntity syntheticPacu(SurgicalScheduleEntity schedule) {
        AnesthesiaPacuLogEntity log = new AnesthesiaPacuLogEntity();
        log.setFacilityId(facility);
        log.setSurgeryId(schedule.getId());
        log.setAsaClass("ASA_II");
        log.setInductionAgent("Synthetic agent");
        log.setAnesthetistId("synthetic.clinician");
        log.setPacuAldreteScore(7);
        return log;
    }

    @Test
    void legacyPacuRejectsMissingAndForeignFacilityBeforeLookup() {
        AnesthesiaPacuLogEntity log = syntheticPacu(new SurgicalScheduleEntity());
        log.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.recordAnesthesiaAndPacu(log));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.recordAnesthesiaAndPacu(log));
        verifyNoInteractions(surgeryRepo, pacuRepo);
    }

    @Test
    void legacyPacuCannotReferenceForeignOrUnexpectedSchedule() {
        SurgicalScheduleEntity schedule = new SurgicalScheduleEntity();
        schedule.setFacilityId(UUID.randomUUID());
        AnesthesiaPacuLogEntity log = syntheticPacu(schedule);
        when(surgeryRepo.findByIdAndFacilityId(schedule.getId(), facility)).thenReturn(Optional.empty(), Optional.of(schedule));
        assertThrows(NoSuchElementException.class, () -> service.recordAnesthesiaAndPacu(log));
        assertThrows(AccessDeniedException.class, () -> service.recordAnesthesiaAndPacu(log));
        verify(surgeryRepo, never()).findById(any());
        verifyNoInteractions(pacuRepo);
    }

    @Test
    void legacyPacuRejectsMissingEvidenceAndInvalidScoreWithoutWrite() {
        SurgicalScheduleEntity schedule = new SurgicalScheduleEntity();
        schedule.setFacilityId(facility);
        when(surgeryRepo.findByIdAndFacilityId(schedule.getId(), facility)).thenReturn(Optional.of(schedule));
        AnesthesiaPacuLogEntity log = syntheticPacu(schedule);
        log.setPacuAldreteScore(11);
        assertThrows(IllegalArgumentException.class, () -> service.recordAnesthesiaAndPacu(log));
        log.setPacuAldreteScore(7);
        log.setAsaClass(null);
        assertThrows(IllegalArgumentException.class, () -> service.recordAnesthesiaAndPacu(log));
        log.setAsaClass("ASA_II");
        log.setInductionAgent(null);
        assertThrows(IllegalArgumentException.class, () -> service.recordAnesthesiaAndPacu(log));
        log.setInductionAgent("Synthetic agent");
        log.setAnesthetistId(null);
        assertThrows(IllegalArgumentException.class, () -> service.recordAnesthesiaAndPacu(log));
        verifyNoInteractions(pacuRepo);
    }

    @Test
    void legacyPacuPersistsNewRecordWithinAuthorizedScheduleWithoutInventingEvidence() {
        SurgicalScheduleEntity schedule = new SurgicalScheduleEntity();
        schedule.setFacilityId(facility);
        when(surgeryRepo.findByIdAndFacilityId(schedule.getId(), facility)).thenReturn(Optional.of(schedule));
        AnesthesiaPacuLogEntity log = syntheticPacu(schedule);
        AnesthesiaPacuLogEntity saved = service.recordAnesthesiaAndPacu(log);
        assertNotSame(log, saved);
        assertNotEquals(log.getId(), saved.getId());
        assertEquals(facility, saved.getFacilityId());
        assertEquals(schedule.getId(), saved.getSurgeryId());
        assertEquals(log.getAsaClass(), saved.getAsaClass());
        assertEquals(log.getInductionAgent(), saved.getInductionAgent());
        assertEquals(log.getAnesthetistId(), saved.getAnesthetistId());
        assertEquals(log.getPacuAldreteScore(), saved.getPacuAldreteScore());
        verify(pacuRepo).save(saved);
    }

    @Test
    void legacyWorkforceRawWritesCannotBypassVerificationOrScope() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        WorkforceRosterRepository rosters = mock(WorkforceRosterRepository.class);
        WorkforceRosterController controller = new WorkforceRosterController(credentials, rosters);
        PractitionerCredentialEntity credential = new PractitionerCredentialEntity();
        WorkforceRosterEntity roster = new WorkforceRosterEntity();
        credential.setFacilityId(facility);
        roster.setFacilityId(facility);
        assertThrows(AccessDeniedException.class, () -> controller.registerCredential(credential));
        assertThrows(AccessDeniedException.class, () -> controller.assignRoster(roster));
        credential.setFacilityId(UUID.randomUUID());
        roster.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> controller.registerCredential(credential));
        assertThrows(AccessDeniedException.class, () -> controller.assignRoster(roster));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> controller.registerCredential(credential));
        assertThrows(AccessDeniedException.class, () -> controller.assignRoster(roster));
        verifyNoInteractions(credentials, rosters);
    }

    @Test
    void legacyRosterReadRejectsForeignOrMissingScopeBeforeQuery() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        WorkforceRosterRepository rosters = mock(WorkforceRosterRepository.class);
        WorkforceRosterController controller = new WorkforceRosterController(credentials, rosters);
        java.time.LocalDate date = java.time.LocalDate.of(2026, 12, 4);
        assertThrows(AccessDeniedException.class, () -> controller.getRosters(UUID.randomUUID(), date));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> controller.getRosters(facility, date));
        verifyNoInteractions(credentials, rosters);
    }

    @Test
    void legacyRosterReadPreservesAuthorizedRowsAndRejectsUnexpectedScopeOrDate() {
        CredentialRepository credentials = mock(CredentialRepository.class);
        WorkforceRosterRepository rosters = mock(WorkforceRosterRepository.class);
        WorkforceRosterController controller = new WorkforceRosterController(credentials, rosters);
        java.time.LocalDate date = java.time.LocalDate.of(2026, 12, 4);
        WorkforceRosterEntity valid = new WorkforceRosterEntity();
        valid.setFacilityId(facility);
        valid.setShiftDate(date);
        WorkforceRosterEntity foreign = new WorkforceRosterEntity();
        foreign.setFacilityId(UUID.randomUUID());
        foreign.setShiftDate(date);
        WorkforceRosterEntity wrongDate = new WorkforceRosterEntity();
        wrongDate.setFacilityId(facility);
        wrongDate.setShiftDate(date.plusDays(1));
        when(rosters.findByFacilityIdAndShiftDate(facility, date))
                .thenReturn(List.of(valid), List.of(valid, foreign), List.of(wrongDate), List.of());
        assertEquals(List.of(valid), controller.getRosters(facility, date));
        assertThrows(AccessDeniedException.class, () -> controller.getRosters(facility, date));
        assertThrows(AccessDeniedException.class, () -> controller.getRosters(facility, date));
        assertTrue(controller.getRosters(facility, date).isEmpty());
        verify(rosters, times(4)).findByFacilityIdAndShiftDate(facility, date);
        verifyNoMoreInteractions(rosters);
        verifyNoInteractions(credentials);
    }
}
