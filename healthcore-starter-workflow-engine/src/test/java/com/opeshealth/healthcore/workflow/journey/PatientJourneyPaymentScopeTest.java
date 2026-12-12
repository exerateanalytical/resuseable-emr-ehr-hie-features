package com.opeshealth.healthcore.workflow.journey;

import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.workflow.journey.ClinicalJourneyContracts.PaymentClearanceOutcome;
import com.opeshealth.healthcore.workflow.journey.PatientJourneyEntities.*;
import com.opeshealth.healthcore.workflow.journey.PatientJourneyOrchestratorService.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatientJourneyPaymentScopeTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final String key = "synthetic-payment-release";
    private final DepartmentOrderRoutingRepository routing = mock(DepartmentOrderRoutingRepository.class);
    private final DurableProcessedEventRepository processed = mock(DurableProcessedEventRepository.class);
    private final OutboxRelayService.OutboxRepository outbox = mock(OutboxRelayService.OutboxRepository.class);
    private final PatientJourneyOrchestratorService service = new PatientJourneyOrchestratorService(
            null, null, routing, null, null, processed, outbox, null, List.of());
    private Optional<UUID> previous;

    @BeforeEach
    void isolateContext() {
        previous = FacilityContext.getFacilityId();
        FacilityContext.clear();
    }

    @AfterEach
    void restoreContext() {
        FacilityContext.clear();
        previous.ifPresent(FacilityContext::setFacilityId);
    }

    private DepartmentOrderRoutingEntity heldOrder() {
        var row = new DepartmentOrderRoutingEntity();
        row.setFacilityId(facility);
        row.setOrderId(order);
        row.setPatientId(UUID.randomUUID());
        row.setEncounterId(UUID.randomUUID());
        row.setFinancialClearance(PaymentClearanceOutcome.PAYMENT_PENDING);
        row.setRoutingStatus(OrderRoutingStatus.ROUTED_AWAITING_CLEARANCE);
        return row;
    }

    private DurableProcessedEventEntity event() {
        var event = new DurableProcessedEventEntity();
        event.setFacilityId(facility);
        event.setIdempotencyKey(key);
        event.setEventType("ServiceCleared");
        return event;
    }

    private DepartmentOrderRoutingEntity release(UUID requestedFacility, UUID requestedOrder) {
        return service.confirmPaymentAndReleaseOrder(requestedFacility, requestedOrder,
                PaymentClearanceOutcome.PAID, key, "synthetic.cashier");
    }

    @Test
    void missingForeignOrNullScopeIsDeniedBeforeLookup() {
        assertThrows(AccessDeniedException.class, () -> release(facility, order));
        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> release(facility, order));
        FacilityContext.setFacilityId(facility);
        assertThrows(AccessDeniedException.class, () -> release(null, order));
        assertThrows(AccessDeniedException.class, () -> release(facility, null));
        verifyNoInteractions(routing, processed, outbox);
    }

    @Test
    void invalidPaymentCommandIsRejectedBeforeLookup() {
        FacilityContext.setFacilityId(facility);
        assertThrows(IllegalArgumentException.class, () -> service.confirmPaymentAndReleaseOrder(
                facility, order, PaymentClearanceOutcome.PAID, " ", "synthetic.cashier"));
        assertThrows(IllegalArgumentException.class, () -> service.confirmPaymentAndReleaseOrder(
                facility, order, PaymentClearanceOutcome.PAID, null, "synthetic.cashier"));
        assertThrows(NullPointerException.class, () -> service.confirmPaymentAndReleaseOrder(
                facility, order, null, key, "synthetic.cashier"));
        verifyNoInteractions(routing, processed, outbox);
    }

    @Test
    void mismatchedRoutingRowsAreDeniedWithoutMutation() {
        FacilityContext.setFacilityId(facility);
        for (Consumer<DepartmentOrderRoutingEntity> corrupt : List.<Consumer<DepartmentOrderRoutingEntity>>of(
                row -> row.setFacilityId(UUID.randomUUID()), row -> row.setOrderId(UUID.randomUUID()))) {
            var row = heldOrder();
            corrupt.accept(row);
            when(routing.findByFacilityIdAndOrderId(facility, order)).thenReturn(Optional.of(row));
            assertThrows(AccessDeniedException.class, () -> release(facility, order));
            assertEquals(PaymentClearanceOutcome.PAYMENT_PENDING, row.getFinancialClearance());
            assertEquals(OrderRoutingStatus.ROUTED_AWAITING_CLEARANCE, row.getRoutingStatus());
        }
        verify(routing, times(2)).findByFacilityIdAndOrderId(facility, order);
        verifyNoMoreInteractions(routing);
        verifyNoInteractions(processed, outbox);
    }

    @Test
    void mismatchedReplayMetadataIsDeniedWithoutMutation() {
        FacilityContext.setFacilityId(facility);
        var row = heldOrder();
        when(routing.findByFacilityIdAndOrderId(facility, order)).thenReturn(Optional.of(row));
        for (Consumer<DurableProcessedEventEntity> corrupt : List.<Consumer<DurableProcessedEventEntity>>of(
                e -> e.setFacilityId(UUID.randomUUID()), e -> e.setIdempotencyKey("other"),
                e -> e.setEventType("OtherEvent"))) {
            var replay = event();
            corrupt.accept(replay);
            when(processed.findByFacilityIdAndIdempotencyKey(facility, key)).thenReturn(Optional.of(replay));
            assertThrows(AccessDeniedException.class, () -> release(facility, order));
        }
        assertEquals(PaymentClearanceOutcome.PAYMENT_PENDING, row.getFinancialClearance());
        assertEquals(OrderRoutingStatus.ROUTED_AWAITING_CLEARANCE, row.getRoutingStatus());
        verify(routing, times(3)).findByFacilityIdAndOrderId(facility, order);
        verify(processed, times(3)).findByFacilityIdAndIdempotencyKey(facility, key);
        verifyNoMoreInteractions(routing, processed);
        verifyNoInteractions(outbox);
    }

    @Test
    void authorizedReplayDoesNotRepeatWrites() {
        FacilityContext.setFacilityId(facility);
        var row = heldOrder();
        row.setFinancialClearance(PaymentClearanceOutcome.PAID);
        row.setRoutingStatus(OrderRoutingStatus.ACTIVE_IN_DEPARTMENT);
        when(routing.findByFacilityIdAndOrderId(facility, order)).thenReturn(Optional.of(row));
        when(processed.findByFacilityIdAndIdempotencyKey(facility, key)).thenReturn(Optional.of(event()));
        assertSame(row, release(facility, order));
        verify(routing).findByFacilityIdAndOrderId(facility, order);
        verify(processed).findByFacilityIdAndIdempotencyKey(facility, key);
        verifyNoMoreInteractions(routing, processed);
        verifyNoInteractions(outbox);
    }
}
