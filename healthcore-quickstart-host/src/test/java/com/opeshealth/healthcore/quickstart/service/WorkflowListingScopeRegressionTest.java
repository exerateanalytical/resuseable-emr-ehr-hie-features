package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.workflow.domain.WorkflowEntities.WorkflowDefinitionEntity;
import com.opeshealth.healthcore.workflow.domain.WorkflowEntities.WorkflowInstanceEntity;
import com.opeshealth.healthcore.workflow.service.WorkflowOrchestrationService;
import com.opeshealth.healthcore.workflow.service.WorkflowOrchestrationService.WorkflowDefinitionRepository;
import com.opeshealth.healthcore.workflow.service.WorkflowOrchestrationService.WorkflowInstanceRepository;
import com.opeshealth.healthcore.workflow.service.WorkflowOrchestrationService.WorkflowStepLogRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowListingScopeRegressionTest {
    private final UUID facilityA = UUID.randomUUID();
    private final UUID facilityB = UUID.randomUUID();
    private final WorkflowDefinitionRepository definitions = mock(WorkflowDefinitionRepository.class);
    private final WorkflowInstanceRepository instances = mock(WorkflowInstanceRepository.class);
    private final WorkflowStepLogRepository logs = mock(WorkflowStepLogRepository.class);
    private final OutboxRelayService.OutboxRepository outbox = mock(OutboxRelayService.OutboxRepository.class);
    private final WorkflowOrchestrationService service =
            new WorkflowOrchestrationService(definitions, instances, logs, outbox, List.of(), List.of());

    @Test
    void missingForeignAndNullScopeDenyBeforeAnyRepositoryAccess() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.clear();
            assertThrows(AccessDeniedException.class, () -> service.listActiveByFacility(facilityA));
            assertThrows(AccessDeniedException.class, () -> service.listDefinitions(facilityA));
            FacilityContext.setFacilityId(facilityA);
            assertThrows(AccessDeniedException.class, () -> service.listActiveByFacility(facilityB));
            assertThrows(AccessDeniedException.class, () -> service.listDefinitions(facilityB));
            assertThrows(AccessDeniedException.class, () -> service.listActiveByFacility(null));
            assertThrows(AccessDeniedException.class, () -> service.listDefinitions(null));
            verifyNoInteractions(definitions, instances, logs, outbox);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void scopedListsPreserveRepositoryOrderingAndEmptyResults() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityA);
            var first = instance(facilityA, "ACTIVE");
            var second = instance(facilityA, "ACTIVE");
            var definition = definition(facilityA, true);
            when(instances.findByFacilityIdAndStatusOrderBySlaDeadlineAtAsc(facilityA, "ACTIVE"))
                    .thenReturn(List.of(first, second), List.of());
            when(definitions.findByFacilityIdAndActiveTrueOrderByWorkflowCodeAsc(facilityA))
                    .thenReturn(List.of(definition), List.of());
            assertEquals(List.of(first, second), service.listActiveByFacility(facilityA));
            assertEquals(List.of(definition), service.listDefinitions(facilityA));
            assertTrue(service.listActiveByFacility(facilityA).isEmpty());
            assertTrue(service.listDefinitions(facilityA).isEmpty());
            verify(instances, times(2)).findByFacilityIdAndStatusOrderBySlaDeadlineAtAsc(facilityA, "ACTIVE");
            verify(definitions, times(2)).findByFacilityIdAndActiveTrueOrderByWorkflowCodeAsc(facilityA);
            verifyNoMoreInteractions(instances, definitions);
            verifyNoInteractions(logs, outbox);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void contaminatedRepositoryResultsDenyEntireListing() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facilityA);
            var owned = instance(facilityA, "ACTIVE");
            var ownDefinition = definition(facilityA, true);
            when(instances.findByFacilityIdAndStatusOrderBySlaDeadlineAtAsc(facilityA, "ACTIVE"))
                    .thenReturn(List.of(owned, instance(facilityB, "ACTIVE")),
                            List.of(owned, instance(facilityA, "COMPLETED")),
                            Arrays.asList(owned, null));
            when(definitions.findByFacilityIdAndActiveTrueOrderByWorkflowCodeAsc(facilityA))
                    .thenReturn(List.of(ownDefinition, definition(facilityB, true)),
                            List.of(ownDefinition, definition(facilityA, false)),
                            Arrays.asList(ownDefinition, null));
            for (int i = 0; i < 3; i++) {
                assertThrows(AccessDeniedException.class, () -> service.listActiveByFacility(facilityA));
                assertThrows(AccessDeniedException.class, () -> service.listDefinitions(facilityA));
            }
            verify(instances, times(3)).findByFacilityIdAndStatusOrderBySlaDeadlineAtAsc(facilityA, "ACTIVE");
            verify(definitions, times(3)).findByFacilityIdAndActiveTrueOrderByWorkflowCodeAsc(facilityA);
            verifyNoMoreInteractions(instances, definitions);
            verifyNoInteractions(logs, outbox);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    private WorkflowInstanceEntity instance(UUID facility, String status) {
        var value = new WorkflowInstanceEntity();
        value.setFacilityId(facility);
        value.setStatus(status);
        return value;
    }

    private WorkflowDefinitionEntity definition(UUID facility, boolean active) {
        var value = new WorkflowDefinitionEntity();
        value.setFacilityId(facility);
        value.setActive(active);
        return value;
    }
}
