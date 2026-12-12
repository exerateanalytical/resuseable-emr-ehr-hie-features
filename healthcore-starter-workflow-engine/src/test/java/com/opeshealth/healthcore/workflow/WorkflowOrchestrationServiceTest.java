package com.opeshealth.healthcore.workflow;

import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.workflow.catalog.ReusableWorkflowCatalog;
import com.opeshealth.healthcore.workflow.domain.WorkflowEntities.*;
import com.opeshealth.healthcore.workflow.service.WorkflowOrchestrationService;
import com.opeshealth.healthcore.workflow.service.WorkflowOrchestrationService.*;
import com.opeshealth.healthcore.workflow.spi.WorkflowSpi.WorkflowDomainCategory;
import com.opeshealth.healthcore.workflow.spi.WorkflowSpi.WorkflowPriority;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WorkflowOrchestrationServiceTest {

    private WorkflowDefinitionRepository defRepo;
    private WorkflowInstanceRepository instRepo;
    private WorkflowStepLogRepository stepLogRepo;
    private OutboxRelayService.OutboxRepository outboxRepo;
    private WorkflowOrchestrationService service;
    private UUID facilityId;

    @BeforeEach
    void setUp() {
        defRepo = mock(WorkflowDefinitionRepository.class);
        instRepo = mock(WorkflowInstanceRepository.class);
        stepLogRepo = mock(WorkflowStepLogRepository.class);
        outboxRepo = mock(OutboxRelayService.OutboxRepository.class);
        when(defRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(instRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(stepLogRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(outboxRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new WorkflowOrchestrationService(defRepo, instRepo, stepLogRepo, outboxRepo, List.of(), List.of());
        facilityId = UUID.randomUUID();
        FacilityContext.setFacilityId(facilityId);
    }

    @AfterEach
    void tearDown() {
        FacilityContext.clear();
    }

    @Test
    void seedsCatalogStartsWorkflowAndEnforcesValidStageTransitions() {
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(eq(facilityId), any())).thenReturn(Optional.empty());
        List<WorkflowDefinitionEntity> seeded = service.seedCatalogForFacility(facilityId);
        assertFalse(seeded.isEmpty());

        WorkflowDefinitionEntity def = service.registerCustomDefinition(
                facilityId, "DISCHARGE_FLOW", WorkflowDomainCategory.EMR, "INITIATED",
                Map.of("INITIATED", Set.of("MED_REC_DONE"), "MED_REC_DONE", Set.of("DISCHARGED")),
                Set.of("DISCHARGED"), 60);
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(facilityId, "DISCHARGE_FLOW")).thenReturn(Optional.of(def));

        WorkflowInstanceEntity inst = service.startWorkflow(
                facilityId, "DISCHARGE_FLOW", UUID.randomUUID(), "ENC-01",
                WorkflowPriority.URGENT, Map.of(), "rn.1", "NURSE");
        assertEquals("INITIATED", inst.getCurrentStage());

        when(instRepo.findByIdAndFacilityId(inst.getId(), facilityId)).thenReturn(Optional.of(inst));
        assertThrows(IllegalStateException.class, () ->
                service.transitionWorkflow(inst.getId(), "DISCHARGED", "rn.1", "NURSE", "Skip step", Map.of()));

        WorkflowInstanceEntity next = service.transitionWorkflow(
                inst.getId(), "MED_REC_DONE", "pharm.1", "PHARMACIST", "Med rec complete", Map.of());
        assertEquals("MED_REC_DONE", next.getCurrentStage());
    }

    @Test
    void workflowStartRejectsMissingForeignAndNullFacilityBeforeLookup() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> startSyntheticWorkflow(facilityId));
        FacilityContext.setFacilityId(facilityId);
        assertThrows(AccessDeniedException.class, () -> startSyntheticWorkflow(UUID.randomUUID()));
        assertThrows(AccessDeniedException.class, () -> startSyntheticWorkflow(null));
        verifyNoInteractions(defRepo, instRepo, stepLogRepo, outboxRepo);
    }

    @Test
    void workflowStartRejectsContaminatedGraphBeforeWritesOrFallback() {
        var definition = new WorkflowDefinitionEntity();
        definition.setFacilityId(UUID.randomUUID());
        definition.setWorkflowCode(ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW);
        definition.setActive(true);
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW)).thenReturn(Optional.of(definition));
        assertThrows(AccessDeniedException.class, () -> startSyntheticWorkflow(facilityId));
        definition.setFacilityId(facilityId);
        definition.setWorkflowCode("OTHER_FLOW");
        assertThrows(AccessDeniedException.class, () -> startSyntheticWorkflow(facilityId));
        definition.setWorkflowCode(ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW);
        definition.setActive(false);
        assertThrows(AccessDeniedException.class, () -> startSyntheticWorkflow(facilityId));
        verifyNoInteractions(instRepo, stepLogRepo, outboxRepo);
        verify(defRepo, times(3)).findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW);
        verifyNoMoreInteractions(defRepo);
    }

    @Test
    void transitionRejectsForeignGraphBeforeMutationOrHooks() {
        var instance = new WorkflowInstanceEntity();
        instance.setFacilityId(facilityId);
        instance.setWorkflowCode(ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW);
        instance.setCurrentStage("INITIATED");
        instance.setStatus("ACTIVE");
        var definition = new WorkflowDefinitionEntity();
        definition.setFacilityId(UUID.randomUUID());
        definition.setWorkflowCode(instance.getWorkflowCode());
        definition.setActive(true);
        when(instRepo.findByIdAndFacilityId(instance.getId(), facilityId)).thenReturn(Optional.of(instance));
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, instance.getWorkflowCode())).thenReturn(Optional.of(definition));
        var hook = mock(com.opeshealth.healthcore.workflow.spi.WorkflowSpi.WorkflowStepHookSpi.class);
        var guarded = new WorkflowOrchestrationService(defRepo, instRepo, stepLogRepo, outboxRepo,
                List.of(hook), List.of());
        // Ignore constructor ordering interactions, if any.
        clearInvocations(hook);
        assertThrows(AccessDeniedException.class, () -> guarded.transitionWorkflow(instance.getId(),
                "DISCHARGED", "synthetic.actor", "NURSE", "", Map.of()));
        assertEquals("INITIATED", instance.getCurrentStage());
        assertEquals("ACTIVE", instance.getStatus());
        verify(instRepo, never()).save(any());
        verifyNoInteractions(hook, stepLogRepo, outboxRepo);
    }

    @Test
    void authorizedStartCanUseBuiltInGraphWhenNoCustomDefinitionExists() {
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW)).thenReturn(Optional.empty());
        var instance = startSyntheticWorkflow(facilityId);
        var template = ReusableWorkflowCatalog.requireTemplate(ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW);
        assertEquals(facilityId, instance.getFacilityId());
        assertEquals(template.workflowCode(), instance.getWorkflowCode());
        assertEquals(template.initialStage(), instance.getCurrentStage());
        assertEquals(1, instance.getDefinitionVersion());
        verify(instRepo).save(instance);
        verify(stepLogRepo).save(any());
        verify(outboxRepo).save(any());
    }

    private WorkflowInstanceEntity startSyntheticWorkflow(UUID facility) {
        return service.startWorkflow(facility, ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW,
                UUID.randomUUID(), "synthetic-correlation", WorkflowPriority.ROUTINE,
                Map.of(), "synthetic.actor", "NURSE");
    }

    @Test
    void catalogSeedRejectsMissingForeignAndNullFacilityBeforeLookup() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.seedCatalogForFacility(facilityId));
        FacilityContext.setFacilityId(facilityId);
        assertThrows(AccessDeniedException.class, () -> service.seedCatalogForFacility(UUID.randomUUID()));
        assertThrows(AccessDeniedException.class, () -> service.seedCatalogForFacility(null));
        verifyNoInteractions(defRepo, instRepo, stepLogRepo, outboxRepo);
    }

    @Test
    void catalogSeedRejectsContaminatedExistingDefinitionBeforeAnySave() {
        String code = ReusableWorkflowCatalog.CHW_OUTBREAK_ESCALATION_FLOW;
        var previous = new WorkflowDefinitionEntity();
        previous.setFacilityId(UUID.randomUUID());
        previous.setWorkflowCode(code);
        previous.setActive(true);
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, code)).thenReturn(Optional.of(previous));
        assertThrows(AccessDeniedException.class, () -> service.seedCatalogForFacility(facilityId));
        previous.setFacilityId(facilityId);
        previous.setWorkflowCode("OTHER_FLOW");
        assertThrows(AccessDeniedException.class, () -> service.seedCatalogForFacility(facilityId));
        previous.setWorkflowCode(code);
        previous.setActive(false);
        assertThrows(AccessDeniedException.class, () -> service.seedCatalogForFacility(facilityId));
        verify(defRepo, never()).save(any());
        verifyNoInteractions(instRepo, stepLogRepo, outboxRepo);
    }

    @Test
    void catalogSeedCreatesOnlyMissingOwnedDefinitionsAndIsSequentiallyIdempotent() {
        Map<String, WorkflowDefinitionEntity> persisted = new HashMap<>();
        var existing = new WorkflowDefinitionEntity();
        existing.setFacilityId(facilityId);
        existing.setWorkflowCode(ReusableWorkflowCatalog.OPD_CONSULTATION_FLOW);
        existing.setVersionNumber(4);
        existing.setActive(true);
        persisted.put(existing.getWorkflowCode(), existing);
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                eq(facilityId), any())).thenAnswer(i -> Optional.ofNullable(persisted.get(i.getArgument(1))));
        when(defRepo.save(any())).thenAnswer(i -> {
            WorkflowDefinitionEntity def = i.getArgument(0);
            assertEquals(facilityId, def.getFacilityId());
            assertTrue(def.isActive());
            assertEquals(1, def.getVersionNumber());
            assertNull(persisted.putIfAbsent(def.getWorkflowCode(), def));
            return def;
        });
        int expected = ReusableWorkflowCatalog.allTemplates().size() - 1;
        assertEquals(expected, service.seedCatalogForFacility(facilityId).size());
        assertTrue(service.seedCatalogForFacility(facilityId).isEmpty());
        assertEquals(ReusableWorkflowCatalog.allTemplates().keySet(), persisted.keySet());
        assertSame(existing, persisted.get(existing.getWorkflowCode()));
        assertEquals(4, existing.getVersionNumber());
        verify(defRepo, times(expected)).save(any());
        verifyNoInteractions(instRepo, stepLogRepo, outboxRepo);
    }

    @Test
    void customDefinitionPublicationRejectsMissingForeignAndNullFacilityBeforeLookup() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> publishDefinition(facilityId));
        FacilityContext.setFacilityId(facilityId);
        assertThrows(AccessDeniedException.class, () -> publishDefinition(UUID.randomUUID()));
        assertThrows(AccessDeniedException.class, () -> publishDefinition(null));
        verifyNoInteractions(defRepo, instRepo, stepLogRepo, outboxRepo);
    }

    @Test
    void customDefinitionPublicationRejectsContaminatedPreviousVersionWithoutMutation() {
        var previous = new WorkflowDefinitionEntity();
        previous.setFacilityId(UUID.randomUUID());
        previous.setWorkflowCode("DISCHARGE_FLOW");
        previous.setVersionNumber(4);
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, "DISCHARGE_FLOW")).thenReturn(Optional.of(previous));
        assertThrows(AccessDeniedException.class, () -> publishDefinition(facilityId));
        assertTrue(previous.isActive());
        previous.setFacilityId(facilityId);
        previous.setWorkflowCode("OTHER_FLOW");
        assertThrows(AccessDeniedException.class, () -> publishDefinition(facilityId));
        assertTrue(previous.isActive());
        previous.setWorkflowCode("DISCHARGE_FLOW");
        previous.setActive(false);
        assertThrows(AccessDeniedException.class, () -> publishDefinition(facilityId));
        assertFalse(previous.isActive());
        assertEquals(4, previous.getVersionNumber());
        verify(defRepo, times(3)).findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, "DISCHARGE_FLOW");
        verify(defRepo, never()).save(any());
        verifyNoInteractions(instRepo, stepLogRepo, outboxRepo);
    }

    @Test
    void customDefinitionPublicationVersionsOnlyOwnedActiveDefinition() {
        var previous = new WorkflowDefinitionEntity();
        previous.setFacilityId(facilityId);
        previous.setWorkflowCode("DISCHARGE_FLOW");
        previous.setVersionNumber(4);
        when(defRepo.findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, "DISCHARGE_FLOW")).thenReturn(Optional.of(previous));
        var next = publishDefinition(facilityId);
        assertFalse(previous.isActive());
        assertTrue(next.isActive());
        assertEquals(facilityId, next.getFacilityId());
        assertEquals("DISCHARGE_FLOW", next.getWorkflowCode());
        assertEquals(5, next.getVersionNumber());
        var ordered = inOrder(defRepo);
        ordered.verify(defRepo).findTopByFacilityIdAndWorkflowCodeAndActiveTrueOrderByVersionNumberDesc(
                facilityId, "DISCHARGE_FLOW");
        ordered.verify(defRepo).save(previous);
        ordered.verify(defRepo).save(next);
        ordered.verifyNoMoreInteractions();
        verifyNoInteractions(instRepo, stepLogRepo, outboxRepo);
    }

    private WorkflowDefinitionEntity publishDefinition(UUID facility) {
        return service.registerCustomDefinition(facility, " discharge_flow ", WorkflowDomainCategory.EMR,
                "INITIATED", Map.of("INITIATED", Set.of("DISCHARGED")), Set.of("DISCHARGED"), 60);
    }

    @Test
    void missingFacilityRejectsTransitionAndTimelineBeforeRepositoryAccess() {
        FacilityContext.clear();
        UUID id = UUID.randomUUID();
        assertThrows(RuntimeException.class, () -> service.transitionWorkflow(id,
                "MED_REC_DONE", "rn.1", "NURSE", "", Map.of()));
        assertThrows(RuntimeException.class, () -> service.getAuditTimeline(id));
        verifyNoInteractions(instRepo, stepLogRepo, defRepo, outboxRepo);
    }

    @Test
    void absentScopedInstanceCannotTransitionOrReadTimeline() {
        UUID id = UUID.randomUUID();
        when(instRepo.findByIdAndFacilityId(id, facilityId)).thenReturn(Optional.empty());
        assertThrows(AccessDeniedException.class, () -> service.transitionWorkflow(id,
                "MED_REC_DONE", "rn.1", "NURSE", "", Map.of()));
        assertThrows(AccessDeniedException.class, () -> service.getAuditTimeline(id));
        verify(instRepo, times(2)).findByIdAndFacilityId(id, facilityId);
        verifyNoMoreInteractions(instRepo);
        verifyNoInteractions(stepLogRepo, defRepo, outboxRepo);
    }

    @Test
    void unexpectedForeignOrWrongInstanceRejectedBeforeHooksOrWrites() {
        WorkflowInstanceEntity foreign = new WorkflowInstanceEntity();
        foreign.setFacilityId(UUID.randomUUID());
        when(instRepo.findByIdAndFacilityId(foreign.getId(), facilityId)).thenReturn(Optional.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.transitionWorkflow(foreign.getId(),
                "MED_REC_DONE", "rn.1", "NURSE", "", Map.of()));
        assertThrows(AccessDeniedException.class, () -> service.getAuditTimeline(foreign.getId()));
        foreign.setFacilityId(facilityId);
        UUID otherId = UUID.randomUUID();
        when(instRepo.findByIdAndFacilityId(otherId, facilityId)).thenReturn(Optional.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.getAuditTimeline(otherId));
        verify(instRepo, never()).save(any());
        verifyNoInteractions(stepLogRepo, defRepo, outboxRepo);
    }

    @Test
    void timelineReturnsOnlyMatchingFacilityAndInstanceLogs() {
        WorkflowInstanceEntity inst = new WorkflowInstanceEntity();
        inst.setFacilityId(facilityId);
        when(instRepo.findByIdAndFacilityId(inst.getId(), facilityId)).thenReturn(Optional.of(inst));
        WorkflowStepLogEntity log = new WorkflowStepLogEntity();
        log.setFacilityId(facilityId);
        log.setInstanceId(inst.getId());
        when(stepLogRepo.findByFacilityIdAndInstanceIdOrderByTransitionedAtAsc(facilityId, inst.getId()))
                .thenReturn(List.of(log));
        assertEquals(List.of(log), service.getAuditTimeline(inst.getId()));
        log.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.getAuditTimeline(inst.getId()));
        log.setFacilityId(facilityId);
        log.setInstanceId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.getAuditTimeline(inst.getId()));
        verifyNoInteractions(defRepo, outboxRepo);
    }
}
