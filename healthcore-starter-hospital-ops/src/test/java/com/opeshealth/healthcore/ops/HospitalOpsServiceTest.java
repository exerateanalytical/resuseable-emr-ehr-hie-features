package com.opeshealth.healthcore.ops;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.*;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.*;

import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HospitalOpsServiceTest {

    private BloodDonorRepository donorRepo;
    private BloodUnitRepository unitRepo;
    private TransfusionReactionRepository reactionRepo;
    private SurgicalScheduleRepository surgeryRepo;
    private AnesthesiaPacuRepository pacuRepo;
    private HospitalOpsService service;

    @BeforeEach
    void setUp() {
        donorRepo = mock(BloodDonorRepository.class);
        unitRepo = mock(BloodUnitRepository.class);
        reactionRepo = mock(TransfusionReactionRepository.class);
        surgeryRepo = mock(SurgicalScheduleRepository.class);
        pacuRepo = mock(AnesthesiaPacuRepository.class);
        when(donorRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(unitRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(reactionRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(surgeryRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(pacuRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new HospitalOpsService(
                unitRepo, donorRepo, reactionRepo, surgeryRepo, pacuRepo,
                mock(TelemedicineRepository.class), mock(ColdChainRepository.class),
                mock(BiomedMaintenanceRepository.class), mock(CrvsRepository.class),
                mock(CredentialRepository.class), mock(WorkforceRosterRepository.class),
                mock(OutboxRelayService.OutboxRepository.class));
    }

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void enforcesTwoPersonBedsideVerificationForBloodIssueAndWhoGateForSurgery() {
        BloodComponentUnitEntity unit = new BloodComponentUnitEntity();
        unit.setStatus("AVAILABLE");
        unit.setExpiryDate(LocalDate.now().plusDays(7));
        UUID facilityId = UUID.randomUUID();
        unit.setFacilityId(facilityId);
        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () ->
                service.verifyAndIssueBloodUnit(unit.getId(), UUID.randomUUID(), "rn.1", "rn.2"));
        FacilityContext.setFacilityId(facilityId);
        when(unitRepo.findForUpdateByIdAndFacilityId(unit.getId(), facilityId)).thenReturn(Optional.of(unit));

        assertThrows(SecurityException.class, () ->
                service.verifyAndIssueBloodUnit(unit.getId(), UUID.randomUUID(), "rn.1", "rn.1"));

        BloodComponentUnitEntity issued = service.verifyAndIssueBloodUnit(
                unit.getId(), UUID.randomUUID(), "rn.1", "rn.2");
        assertEquals("ISSUED", issued.getStatus());
        assertThrows(IllegalStateException.class, () ->
                service.verifyAndIssueBloodUnit(unit.getId(), UUID.randomUUID(), "rn.1", "rn.2"));
        var controller = new HospitalOpsService.BloodBankController(service, unitRepo);
        var retired = assertThrows(ResponseStatusException.class, () ->
                controller.issueBlood(unit.getId(), UUID.randomUUID(), "rn.1", "rn.2"));
        assertEquals(410, retired.getStatusCode().value());

        SurgicalScheduleEntity sched = new SurgicalScheduleEntity();
        sched.setFacilityId(facilityId);
        sched.setWhoChecklistCompleted(false);
        when(surgeryRepo.findByIdAndFacilityId(sched.getId(), facilityId)).thenReturn(Optional.of(sched));
        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.completeSurgeryWithWhoGate(sched.getId(), "UDI-001"));
        FacilityContext.setFacilityId(facilityId);
        assertThrows(IllegalStateException.class, () -> service.completeSurgeryWithWhoGate(sched.getId(), "UDI-001"));

        sched.setWhoChecklistCompleted(true);
        SurgicalScheduleEntity done = service.completeSurgeryWithWhoGate(sched.getId(), "UDI-001");
        assertEquals("COMPLETED", done.getStatus());
        var surgeryController = new HospitalOpsService.SurgeryOtController(service, surgeryRepo);
        SurgicalScheduleEntity newlyScheduled = surgeryController.scheduleSurgery(done);
        assertFalse(newlyScheduled.isWhoChecklistCompleted());
        assertEquals("SCHEDULED", newlyScheduled.getStatus());
        assertNotEquals(done.getId(), newlyScheduled.getId());
    }
}
