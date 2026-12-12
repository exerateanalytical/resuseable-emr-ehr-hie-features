/*
 * =============================================================================
 * Opes HealthCore SDK — Surgery WHO Checklist & PACU Aldrete Tests
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.AnesthesiaPacuLogEntity;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.SurgicalScheduleEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.AnesthesiaPacuRepository;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.SurgicalScheduleRepository;
import com.opeshealth.healthcore.starters.SurgeryOtStarter.PacuAldreteAssessmentRequest;
import com.opeshealth.healthcore.starters.SurgeryOtStarter.PacuDischargeDecision;
import com.opeshealth.healthcore.starters.SurgeryOtStarter.SurgicalPerioperativeService;
import com.opeshealth.healthcore.starters.SurgeryOtStarter.WhoSurgicalChecklistSubmission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SurgicalPerioperativeTest {

    private HospitalOpsService hospitalOps;
    private SurgicalScheduleRepository scheduleRepo;
    private AnesthesiaPacuRepository pacuRepo;
    private SurgicalPerioperativeService service;
    private UUID facility;

    @AfterEach
    void clearScope() { FacilityContext.clear(); }

    @BeforeEach
    void setUp() {
        facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        hospitalOps = mock(HospitalOpsService.class);
        scheduleRepo = mock(SurgicalScheduleRepository.class);
        pacuRepo = mock(AnesthesiaPacuRepository.class);
        service = new SurgicalPerioperativeService(hospitalOps, scheduleRepo, pacuRepo);
    }

    @Test
    void blocksSurgicalClearanceWhenWhoChecklistIncomplete() {
        UUID schedId = UUID.randomUUID();
        SurgicalScheduleEntity sched = scopedSchedule(schedId);

        // Incorrect sponge/instrument count must fail closed, without any state change.
        IllegalStateException error = assertThrows(IllegalStateException.class, () ->
                service.completeWhoSurgicalSafetyChecklist(new WhoSurgicalChecklistSubmission(
                        schedId, true, true, true, true, false, "UNVERIFIED-UDI")));
        assertTrue(error.getMessage().contains("SIGN_OUT"));
        assertFalse(sched.isWhoChecklistCompleted());
        assertEquals("SCHEDULED", sched.getStatus());
        assertNull(sched.getImplantUdi());
        verify(scheduleRepo, never()).save(any());
    }

    @Test
    void everyRecordedGateIsRequiredBeforeChecklistCompletion() {
        UUID schedId = UUID.randomUUID();
        SurgicalScheduleEntity sched = scopedSchedule(schedId);
        for (int missing = 0; missing < 5; missing++) {
            boolean[] gates = {true, true, true, true, true};
            gates[missing] = false;
            var submission = new WhoSurgicalChecklistSubmission(
                    schedId, gates[0], gates[1], gates[2], gates[3], gates[4], null);
            assertThrows(IllegalStateException.class,
                    () -> service.completeWhoSurgicalSafetyChecklist(submission));
            assertFalse(sched.isWhoChecklistCompleted());
            assertEquals("SCHEDULED", sched.getStatus());
        }
        verify(scheduleRepo, never()).save(any());
    }

    @Test
    void allRecordedGatesAllowVerifiedCompletionAndPersistExactlyOnce() {
        UUID schedId = UUID.randomUUID();
        SurgicalScheduleEntity sched = scopedSchedule(schedId);
        when(scheduleRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        SurgicalScheduleEntity result = service.completeWhoSurgicalSafetyChecklist(
                new WhoSurgicalChecklistSubmission(schedId, true, true, true, true, true, "UDI-TEST-01"));
        assertTrue(result.isWhoChecklistCompleted());
        assertEquals("COMPLETED_COUNT_VERIFIED", result.getStatus());
        assertEquals("UDI-TEST-01", result.getImplantUdi());
        verify(scheduleRepo, times(1)).save(sched);
    }

    @Test
    void mapsAssessmentScheduleIdToPersistedSurgeryId() {
        UUID scheduleId = UUID.randomUUID();
        scopedSchedule(scheduleId);
        when(pacuRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        PacuDischargeDecision decision = service.evaluateAndRecordPacuAldreteScore(
                new PacuAldreteAssessmentRequest(scheduleId, 2, 2, 2, 2, 1, 150, "ASA_II"));

        var saved = org.mockito.ArgumentCaptor.forClass(AnesthesiaPacuLogEntity.class);
        verify(pacuRepo).save(saved.capture());
        assertEquals(facility, saved.getValue().getFacilityId());
        assertEquals(scheduleId, saved.getValue().getSurgeryId());
        assertEquals(scheduleId, decision.surgicalScheduleId());
    }

    @Test
    void evaluatesModifiedAldretePacuDischargeCriteria() {
        when(pacuRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        UUID schedId = UUID.randomUUID();
        scopedSchedule(schedId);

        // Score 9/10 with respiration=2 -> cleared
        PacuDischargeDecision cleared = service.evaluateAndRecordPacuAldreteScore(
                new PacuAldreteAssessmentRequest(schedId, 2, 2, 2, 2, 1, 150, "ASA_II"));
        assertTrue(cleared.eligibleForWardDischarge());
        assertEquals(9, cleared.totalAldreteScore());

        // Score 9/10 but respiration=1 -> retain in PACU
        PacuDischargeDecision retained = service.evaluateAndRecordPacuAldreteScore(
                new PacuAldreteAssessmentRequest(schedId, 2, 1, 2, 2, 2, 250, "ASA_III"));
        assertFalse(retained.eligibleForWardDischarge());

        // Out-of-range domain score rejected
        assertThrows(IllegalArgumentException.class, () ->
                service.evaluateAndRecordPacuAldreteScore(
                        new PacuAldreteAssessmentRequest(schedId, 3, 2, 2, 2, 2, 100, "ASA_I")));
    }
    private SurgicalScheduleEntity scopedSchedule(UUID id) {
        SurgicalScheduleEntity schedule = new SurgicalScheduleEntity();
        schedule.setFacilityId(facility);
        when(scheduleRepo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.of(schedule));
        return schedule;
    }

    @Test
    void bothOperationsDenyMissingFacilityBeforeRepositoryAccess() {
        FacilityContext.clear();
        UUID id = UUID.randomUUID();
        assertThrows(AccessDeniedException.class, () -> service.completeWhoSurgicalSafetyChecklist(
                new WhoSurgicalChecklistSubmission(id, true, true, true, true, true, "UDI-TEST")));
        assertThrows(AccessDeniedException.class, () -> service.evaluateAndRecordPacuAldreteScore(
                new PacuAldreteAssessmentRequest(id, 2, 2, 2, 2, 1, 150, "ASA_II")));
        verifyNoInteractions(scheduleRepo, pacuRepo);
    }

    @Test
    void bothOperationsDenyForeignScheduleWithoutUnscopedLookupOrWrites() {
        UUID id = UUID.randomUUID();
        when(scheduleRepo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.empty());
        assertThrows(java.util.NoSuchElementException.class, () -> service.completeWhoSurgicalSafetyChecklist(
                new WhoSurgicalChecklistSubmission(id, true, true, true, true, true, "UDI-TEST")));
        assertThrows(java.util.NoSuchElementException.class, () -> service.evaluateAndRecordPacuAldreteScore(
                new PacuAldreteAssessmentRequest(id, 2, 2, 2, 2, 1, 150, "ASA_II")));
        verify(scheduleRepo, times(2)).findByIdAndFacilityId(id, facility);
        verify(scheduleRepo, never()).findById(any());
        verify(scheduleRepo, never()).save(any());
        verifyNoInteractions(pacuRepo);
    }

    @Test
    void mismatchedRepositoryResultIsRejectedBeforeMutationOrPacuWrite() {
        UUID id = UUID.randomUUID();
        SurgicalScheduleEntity foreign = new SurgicalScheduleEntity();
        foreign.setFacilityId(UUID.randomUUID());
        when(scheduleRepo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.completeWhoSurgicalSafetyChecklist(
                new WhoSurgicalChecklistSubmission(id, true, true, true, true, true, "UDI-TEST")));
        assertThrows(AccessDeniedException.class, () -> service.evaluateAndRecordPacuAldreteScore(
                new PacuAldreteAssessmentRequest(id, 2, 2, 2, 2, 1, 150, "ASA_II")));
        assertFalse(foreign.isWhoChecklistCompleted());
        assertNull(foreign.getImplantUdi());
        assertEquals("SCHEDULED", foreign.getStatus());
        verify(scheduleRepo, never()).save(any());
        verifyNoInteractions(pacuRepo);
    }
}
