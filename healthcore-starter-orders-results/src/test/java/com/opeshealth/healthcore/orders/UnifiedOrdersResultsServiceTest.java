package com.opeshealth.healthcore.orders;

import com.opeshealth.healthcore.orders.domain.OrdersResultsEntities.*;
import com.opeshealth.healthcore.orders.service.UnifiedOrdersResultsService;
import com.opeshealth.healthcore.orders.service.UnifiedOrdersResultsService.*;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UnifiedOrdersResultsServiceTest {

    private OrderSetRepository orderSetRepo;
    private UnifiedOrderRepository orderRepo;
    private OrderSpecimenRepository specimenRepo;
    private ClinicalResultRepository resultRepo;
    private ReflexOrderRuleRepository reflexRuleRepo;
    private UnifiedOrdersResultsService service;

    @BeforeEach
    void setUp() {
        orderSetRepo = mock(OrderSetRepository.class);
        orderRepo = mock(UnifiedOrderRepository.class);
        specimenRepo = mock(OrderSpecimenRepository.class);
        resultRepo = mock(ClinicalResultRepository.class);
        reflexRuleRepo = mock(ReflexOrderRuleRepository.class);
        when(orderSetRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(orderRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(specimenRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(resultRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(reflexRuleRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new UnifiedOrdersResultsService(orderSetRepo, orderRepo, specimenRepo, resultRepo, reflexRuleRepo,
                mock(ClinicalAuditService.class));
    }

    @Test
    void verifiesCriticalResultTriggersReflexOrderAndClosedLoopAck() {
        UUID facId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();

        UnifiedClinicalOrderEntity order = service.placeOrder(facId, new PlaceOrderRequest(
                patientId, null, OrderDomain.LABORATORY, "http://loinc.org", "2823-3", "Serum Potassium",
                OrderPriority.STAT, "Rule out hyperkalemia"), "dr.1");
        when(orderRepo.findByIdAndFacilityId(order.getId(), facId)).thenReturn(Optional.of(order));

        ClinicalResultEntity prelim = service.enterResult(facId, new EnterResultRequest(
                order.getId(), "2823-3", "Serum Potassium", new BigDecimal("6.8"), null, "mmol/L",
                "3.5-5.1", AbnormalFlag.CRITICAL_HIGH), "tech.1");
        assertEquals(ResultStatus.PRELIMINARY, prelim.getStatus());
        when(resultRepo.findByIdAndFacilityId(prelim.getId(), facId)).thenReturn(Optional.of(prelim));

        ReflexOrderRuleEntity rule = service.createReflexRule(facId, new CreateReflexRuleRequest(
                "2823-3", AbnormalFlag.CRITICAL_HIGH, OrderDomain.PROCEDURE, "93000", "STAT 12-Lead ECG", OrderPriority.STAT));
        when(reflexRuleRepo.findByFacilityIdAndTriggerResultCodeAndTriggerFlagAndActiveTrue(
                facId, "2823-3", AbnormalFlag.CRITICAL_HIGH)).thenReturn(List.of(rule));

        VerificationOutcome outcome = service.verifyResult(facId, prelim.getId(), "director.1");
        assertEquals(ResultStatus.FINAL, outcome.verifiedResult().getStatus());
        assertEquals(1, outcome.triggeredReflexOrders().size());
        assertEquals("93000", outcome.triggeredReflexOrders().get(0).getOrderCode());

        ClinicalResultEntity acked = service.acknowledgeCriticalResult(facId, prelim.getId(), "dr.attending",
                "Verbal read-back completed and calcium gluconate ordered");
        assertTrue(acked.isCriticalAckRequired());
        assertEquals("dr.attending", acked.getCriticalAckBy());
        assertNotNull(acked.getCriticalAckAt());
        assertEquals("Verbal read-back completed and calcium gluconate ordered", acked.getCriticalAckNotes());
        var firstAckAt = acked.getCriticalAckAt();
        assertThrows(IllegalStateException.class, () -> service.acknowledgeCriticalResult(
                facId, prelim.getId(), "dr.other", "second acknowledgment"));
        assertEquals(firstAckAt, acked.getCriticalAckAt());
        assertEquals("dr.attending", acked.getCriticalAckBy());
        assertEquals("Verbal read-back completed and calcium gluconate ordered", acked.getCriticalAckNotes());
        assertNotNull(service.toFhirServiceRequest(order));
        assertNotNull(service.toFhirDiagnosticReport(acked));
    }

    @Test
    void missingScopeIsDeniedBeforeRepositoryAccess() {
        assertThrows(AccessDeniedException.class, () -> service.verifyResult(null, UUID.randomUUID(), "synthetic"));
        assertThrows(AccessDeniedException.class, () -> service.cancelOrder(null, UUID.randomUUID(), "synthetic"));
        verifyNoInteractions(resultRepo, orderRepo);
    }

    @Test
    void foreignOrMismatchedResultsCannotBeAcknowledged() {
        UUID facility = UUID.randomUUID();
        UUID requested = UUID.randomUUID();
        ClinicalResultEntity row = new ClinicalResultEntity();
        row.setFacilityId(UUID.randomUUID());
        row.setCriticalAckRequired(true);
        when(resultRepo.findByIdAndFacilityId(requested, facility)).thenReturn(Optional.of(row));
        assertThrows(AccessDeniedException.class, () -> service.acknowledgeCriticalResult(facility, requested, "synthetic", null));
        row.setFacilityId(facility);
        assertThrows(AccessDeniedException.class, () -> service.acknowledgeCriticalResult(facility, requested, "synthetic", null));
        row.setId(requested);
        row.setFacilityId(null);
        assertThrows(AccessDeniedException.class, () -> service.acknowledgeCriticalResult(facility, requested, "synthetic", null));
        assertNull(row.getCriticalAckAt());
        verify(resultRepo, never()).save(any());
    }

    @Test
    void foreignOrMismatchedOrderCannotBeCancelled() {
        UUID facility = UUID.randomUUID();
        UUID requested = UUID.randomUUID();
        UnifiedClinicalOrderEntity row = new UnifiedClinicalOrderEntity();
        row.setFacilityId(UUID.randomUUID());
        when(orderRepo.findByIdAndFacilityId(requested, facility)).thenReturn(Optional.of(row));
        assertThrows(AccessDeniedException.class, () -> service.cancelOrder(facility, requested, "synthetic"));
        row.setFacilityId(facility);
        assertThrows(AccessDeniedException.class, () -> service.cancelOrder(facility, requested, "synthetic"));
        assertEquals(OrderStatus.ORDERED, row.getStatus());
        verify(orderRepo, never()).save(any());
    }

    @Test
    void resultWithMismatchedPatientCannotBeVerified() {
        UUID facility = UUID.randomUUID();
        UnifiedClinicalOrderEntity order = new UnifiedClinicalOrderEntity();
        order.setFacilityId(facility);
        order.setPatientId(UUID.randomUUID());
        ClinicalResultEntity result = new ClinicalResultEntity();
        result.setFacilityId(facility);
        result.setOrderId(order.getId());
        result.setPatientId(UUID.randomUUID());
        when(resultRepo.findByIdAndFacilityId(result.getId(), facility)).thenReturn(Optional.of(result));
        when(orderRepo.findByIdAndFacilityId(order.getId(), facility)).thenReturn(Optional.of(order));
        assertThrows(AccessDeniedException.class, () -> service.verifyResult(facility, result.getId(), "synthetic"));
        assertEquals(ResultStatus.PRELIMINARY, result.getStatus());
        assertEquals(OrderStatus.ORDERED, order.getStatus());
        verify(resultRepo, never()).save(any());
        verify(orderRepo, never()).save(any());
        verifyNoInteractions(reflexRuleRepo);
    }
}
