package com.opeshealth.healthcore.workflow.journey;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.workflow.journey.ClinicalJourneyContracts.*;
import com.opeshealth.healthcore.workflow.journey.PatientJourneyEntities.DepartmentOrderRoutingEntity;
import com.opeshealth.healthcore.workflow.journey.PatientJourneyEntities.OrderTargetDepartment;
import com.opeshealth.healthcore.workflow.journey.PatientJourneyOrchestratorService.*;
import com.opeshealth.healthcore.workflow.service.WorkflowOrchestrationService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatientJourneyRoutingScopeTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final UUID encounter = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID parent = UUID.randomUUID();
    private final String key = "synthetic-routing-key";
    private final WorkflowOrchestrationService workflows = mock(WorkflowOrchestrationService.class);
    private final DepartmentOrderRoutingRepository routing = mock(DepartmentOrderRoutingRepository.class);
    private final WorkflowSubflowLinkRepository links = mock(WorkflowSubflowLinkRepository.class);
    private final OutboxRelayService.OutboxRepository outbox = mock(OutboxRelayService.OutboxRepository.class);
    private final WorkflowBillingClearancePolicySpi billing = mock(WorkflowBillingClearancePolicySpi.class);
    private final PatientJourneyOrchestratorService service = new PatientJourneyOrchestratorService(
            workflows, links, routing, null, null, null, outbox, billing, List.of());
    private final FacilityBillingPolicyConfig policy = FacilityBillingPolicyConfig.defaultFacilityPolicy();

    private RouteSignedOrderCommand command(UUID requestedFacility) {
        return new RouteSignedOrderCommand(requestedFacility, patient, encounter, parent, order,
                OrderTargetDepartment.LABORATORY, null, false, false, false, false, false,
                5000, 0, "synthetic.actor", key);
    }

    private DepartmentOrderRoutingEntity record() {
        var entity = new DepartmentOrderRoutingEntity();
        entity.setFacilityId(facility);
        entity.setPatientId(patient);
        entity.setEncounterId(encounter);
        entity.setOrderId(order);
        entity.setParentWorkflowId(parent);
        entity.setTargetDepartment(OrderTargetDepartment.LABORATORY);
        entity.setIdempotencyKey(key);
        return entity;
    }

    @Test
    void missingForeignAndNullFacilityAreDeniedBeforeAnyLookupOrSideEffect() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.clear();
            assertThrows(AccessDeniedException.class, () -> service.routeSignedOrder(command(facility), policy));
            FacilityContext.setFacilityId(UUID.randomUUID());
            assertThrows(AccessDeniedException.class, () -> service.routeSignedOrder(command(facility), policy));
            FacilityContext.setFacilityId(facility);
            assertThrows(AccessDeniedException.class, () -> service.routeSignedOrder(command(null), policy));
            verifyNoInteractions(routing, workflows, links, outbox, billing);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void authorizedReplayReturnsOriginalRecordWithoutRepeatingSideEffects() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facility);
            var original = record();
            when(routing.findByFacilityIdAndIdempotencyKey(facility, key)).thenReturn(Optional.of(original));
            assertSame(original, service.routeSignedOrder(command(facility), policy));
            verify(routing).findByFacilityIdAndIdempotencyKey(facility, key);
            verifyNoMoreInteractions(routing);
            verifyNoInteractions(workflows, links, outbox, billing);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }

    @Test
    void contaminatedOrConflictingReplayIsDeniedWithoutMutation() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facility);
            List<Consumer<DepartmentOrderRoutingEntity>> corruptions = List.of(
                    r -> r.setFacilityId(UUID.randomUUID()),
                    r -> r.setIdempotencyKey("different-key"),
                    r -> r.setPatientId(UUID.randomUUID()),
                    r -> r.setEncounterId(UUID.randomUUID()),
                    r -> r.setOrderId(UUID.randomUUID()),
                    r -> r.setParentWorkflowId(UUID.randomUUID()),
                    r -> r.setTargetDepartment(OrderTargetDepartment.RADIOLOGY),
                    r -> r.setExternalPharmacyCode("different-target"));
            for (var corrupt : corruptions) {
                var row = record();
                corrupt.accept(row);
                when(routing.findByFacilityIdAndIdempotencyKey(facility, key)).thenReturn(Optional.of(row));
                assertThrows(AccessDeniedException.class, () -> service.routeSignedOrder(command(facility), policy));
            }
            verify(routing, times(corruptions.size())).findByFacilityIdAndIdempotencyKey(facility, key);
            verifyNoMoreInteractions(routing);
            verifyNoInteractions(workflows, links, outbox, billing);
        } finally {
            FacilityContext.clear();
            previous.ifPresent(FacilityContext::setFacilityId);
        }
    }
}
