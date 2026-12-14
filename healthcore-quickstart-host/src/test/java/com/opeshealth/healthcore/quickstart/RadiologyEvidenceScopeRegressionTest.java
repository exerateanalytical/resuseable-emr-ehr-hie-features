package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.RadiologyWorklistService;
import com.opeshealth.healthcore.quickstart.service.RadiologyWorklistService.*;
import com.opeshealth.healthcore.quickstart.service.FhirSubscriptionTopicService;
import com.opeshealth.healthcore.quickstart.service.FhirSubscriptionTopicService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class RadiologyEvidenceScopeRegressionTest {
    private final UUID owner = UUID.randomUUID(), foreign = UUID.randomUUID(), patient = UUID.randomUUID();
    private final FhirSubscriptionTopicService subscriptions = new FhirSubscriptionTopicService();
    private final RadiologyWorklistService service = new RadiologyWorklistService(null, subscriptions);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void cleanup() { FacilityContext.clear(); }

    private ScheduleImagingOrderRequest schedule(UUID facility) {
        return new ScheduleImagingOrderRequest(facility, patient, "synthetic-orderer", ImagingModality.CT,
                "TEST", "Synthetic imaging", "CHEST", "Synthetic indication", "SYNTHETIC", false);
    }

    private MppsUpdateRequest completed() {
        return new MppsUpdateRequest(MppsStatus.COMPLETED, "synthetic-technologist", 1, 1);
    }

    private RadiologyReportSignOffRequest sign(UUID order) {
        return new RadiologyReportSignOffRequest(order, "synthetic-reader", "Synthetic finding",
                "Synthetic impression", true, "SYNTHETIC", false);
    }

    @Test void institutionCannotEstablishOrSwitchScope() {
        assertThrows(AccessDeniedException.class, () -> service.scheduleModalityWorklistOrder(schedule(owner)));
        assertThrows(AccessDeniedException.class, () -> service.queryModalityWorklist(null, null));
        assertThrows(AccessDeniedException.class, service::listUnacknowledgedCriticalFindings);
        FacilityContext.setFacilityId(foreign);
        assertThrows(AccessDeniedException.class, () -> service.scheduleModalityWorklistOrder(schedule(owner)));
        FacilityContext.setFacilityId(owner);
        assertEquals(owner, service.scheduleModalityWorklistOrder(schedule(null)).facilityId());
    }

    @Test void foreignInstitutionCannotReadOrMutateOrdersAndReports() {
        FacilityContext.setFacilityId(owner);
        var order = service.scheduleModalityWorklistOrder(schedule(null));
        service.updateMppsStatus(order.orderId(), completed());
        var report = service.signRadiologyReport(sign(order.orderId()));
        FacilityContext.setFacilityId(foreign);
        assertTrue(service.queryModalityWorklist(null, null).isEmpty());
        assertTrue(service.listUnacknowledgedCriticalFindings().isEmpty());
        assertThrows(NoSuchElementException.class, () -> service.updateMppsStatus(order.orderId(), completed()));
        assertThrows(NoSuchElementException.class, () -> service.signRadiologyReport(sign(order.orderId())));
        assertThrows(NoSuchElementException.class, () -> service.acknowledgeCriticalFinding(report.reportId(), "synthetic-orderer"));
        FacilityContext.setFacilityId(owner);
        assertEquals(report.reportId(), service.listUnacknowledgedCriticalFindings().getFirst().reportId());
    }

    @Test void missingAcquisitionStatusCannotEstablishCompletedStudy() {
        FacilityContext.setFacilityId(owner);
        var order = service.scheduleModalityWorklistOrder(schedule(null));
        assertThrows(IllegalArgumentException.class, () -> service.updateMppsStatus(order.orderId(), null));
        assertThrows(IllegalArgumentException.class, () -> service.updateMppsStatus(order.orderId(),
                new MppsUpdateRequest(null, "synthetic", 1, 1)));
        assertThrows(IllegalArgumentException.class, () -> service.updateMppsStatus(order.orderId(),
                new MppsUpdateRequest(MppsStatus.COMPLETED, "synthetic", -1, 1)));
        assertThrows(IllegalStateException.class, () -> service.signRadiologyReport(sign(order.orderId())));
        assertEquals(MppsStatus.SCHEDULED, service.queryModalityWorklist(null, null).getFirst().mppsStatus());
    }

    @Test void criticalRadiologyUsesDedicatedTopicWithoutClaimingDelivery() {
        FacilityContext.setFacilityId(owner);
        var sub = subscriptions.createSubscription(new SubscriptionRegistrationRequest(owner,
                FhirSubscriptionTopicService.TOPIC_CRITICAL_RADIOLOGY_FINDING,
                ChannelType.IN_APP, null, "synthetic-signing-key", null, Map.of(), "Synthetic subscriber"));
        var order = service.scheduleModalityWorklistOrder(schedule(null));
        service.updateMppsStatus(order.orderId(), completed());
        var report = service.signRadiologyReport(sign(order.orderId()));
        var delivery = subscriptions.listDeliveries(sub.subscriptionId(), null).getFirst();
        assertEquals("PREPARED_NOT_DELIVERED", delivery.deliveryStatus());
        assertNull(delivery.deliveredAt());
        assertEquals("PENDING_CRITICAL_ACKNOWLEDGMENT", report.acknowledgmentStatus());
        assertEquals(0L, subscriptions.getSubscription(sub.subscriptionId()).eventsDeliveredCount());
    }
}
