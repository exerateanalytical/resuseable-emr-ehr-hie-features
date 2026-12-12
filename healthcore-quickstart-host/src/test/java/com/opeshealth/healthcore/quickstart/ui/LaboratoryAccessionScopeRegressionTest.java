package com.opeshealth.healthcore.quickstart.ui;

import com.opeshealth.healthcore.orders.domain.OrdersResultsEntities.OrderDomain;
import com.opeshealth.healthcore.orders.domain.OrdersResultsEntities.OrderStatus;
import com.opeshealth.healthcore.orders.domain.OrdersResultsEntities.UnifiedClinicalOrderEntity;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class LaboratoryAccessionScopeRegressionTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();

    private UnifiedClinicalOrderEntity order() {
        var order = new UnifiedClinicalOrderEntity();
        order.setFacilityId(facility);
        order.setPatientId(patient);
        order.setOrderDomain(OrderDomain.LABORATORY);
        order.setStatus(OrderStatus.ORDERED);
        order.setCodeSystem("http://loinc.org");
        order.setOrderCode("24323-8");
        return order;
    }

    @AfterEach void clearContext() { FacilityContext.clear(); }

    @Test void retainsActualOrderLinkAndBarcode() {
        var order = order();
        var specimen = ExtendedHospitalWorkstationController.accessionEvidence(
                facility, patient, order.getId(), order, " SERUM ", " SYNTH-001 ");
        assertEquals(order.getId(), specimen.getLabOrderId());
        assertEquals(facility, specimen.getFacilityId());
        assertEquals(patient, specimen.getPatientId());
        assertEquals("SERUM", specimen.getSpecimenType());
        assertEquals("SYNTH-001", specimen.getAccessionBarcode());
    }

    @Test void rejectsForeignFacilityPatientAndOrder() {
        var order = order();
        assertThrows(SecurityException.class, () -> ExtendedHospitalWorkstationController.accessionEvidence(
                UUID.randomUUID(), patient, order.getId(), order, "SERUM", null));
        assertThrows(SecurityException.class, () -> ExtendedHospitalWorkstationController.accessionEvidence(
                facility, UUID.randomUUID(), order.getId(), order, "SERUM", null));
        assertThrows(SecurityException.class, () -> ExtendedHospitalWorkstationController.accessionEvidence(
                facility, patient, UUID.randomUUID(), order, "SERUM", null));
    }

    @Test void rejectsCancelledNonLaboratoryAndUncodedOrders() {
        var order = order();
        order.setStatus(OrderStatus.CANCELLED);
        assertThrows(SecurityException.class, () -> ExtendedHospitalWorkstationController.accessionEvidence(
                facility, patient, order.getId(), order, "SERUM", null));
        order.setStatus(OrderStatus.ORDERED);
        order.setOrderDomain(OrderDomain.IMAGING);
        assertThrows(SecurityException.class, () -> ExtendedHospitalWorkstationController.accessionEvidence(
                facility, patient, order.getId(), order, "SERUM", null));
        order.setOrderDomain(OrderDomain.LABORATORY);
        order.setCodeSystem(null);
        assertThrows(SecurityException.class, () -> ExtendedHospitalWorkstationController.accessionEvidence(
                facility, patient, order.getId(), order, "SERUM", null));
    }

    @Test void missingFacilityCannotFallBackToDemoFacilityOrWrite() {
        FacilityContext.clear();
        var controller = new ExtendedHospitalWorkstationController(null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null);
        var redirect = new RedirectAttributesModelMap();
        assertEquals("redirect:/ui/laboratory",
                controller.accessionSpecimen(patient, "SERUM", UUID.randomUUID(), null, redirect));
        assertTrue(redirect.getFlashAttributes().containsKey("error"));
        assertFalse(redirect.getFlashAttributes().containsKey("notice"));
    }
}
