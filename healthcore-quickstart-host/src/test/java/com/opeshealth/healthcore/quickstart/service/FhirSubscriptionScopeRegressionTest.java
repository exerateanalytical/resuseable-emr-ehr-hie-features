package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import static com.opeshealth.healthcore.quickstart.service.FhirSubscriptionTopicService.*;
import static org.junit.jupiter.api.Assertions.*;

class FhirSubscriptionScopeRegressionTest {
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), patient = UUID.randomUUID();
    private final FhirSubscriptionTopicService service = new FhirSubscriptionTopicService();
    @BeforeEach void setup() { FacilityContext.clear(); }
    @AfterEach void cleanup() { FacilityContext.clear(); }
    private SubscriptionRegistrationRequest registration(UUID facility, Map<String,String> filters) {
        return new SubscriptionRegistrationRequest(facility, TOPIC_MDRO_OUTBREAK_DETECTED,
                ChannelType.IN_APP, null, "synthetic-signing-key", null, filters, "Synthetic subscriber");
    }
    private SubscriptionEventDispatchRequest event(UUID facility, UUID p) {
        return new SubscriptionEventDispatchRequest(facility, TOPIC_MDRO_OUTBREAK_DETECTED,
                "DiagnosticReport", "synthetic", p, "HIGH", "Synthetic event", Map.of());
    }
    @Test void missingAndForeignScopeRejected() {
        assertThrows(AccessDeniedException.class, () -> service.createSubscription(registration(a, Map.of())));
        assertThrows(AccessDeniedException.class, () -> service.publishClinicalEvent(event(a, patient)));
        assertThrows(AccessDeniedException.class, () -> service.listSubscriptions(null, null));
        assertThrows(AccessDeniedException.class, () -> service.listDeliveries(null, null));
        FacilityContext.setFacilityId(a);
        assertThrows(AccessDeniedException.class, () -> service.createSubscription(registration(b, Map.of())));
        assertThrows(AccessDeniedException.class, () -> service.publishClinicalEvent(event(b, patient)));
        assertThrows(AccessDeniedException.class, () -> service.listSubscriptions(b, null));
    }
    @Test void registrationsAndHistoryRemainScoped() {
        FacilityContext.setFacilityId(a);
        var sa = service.createSubscription(registration(null, Map.of()));
        FacilityContext.setFacilityId(b);
        var sb = service.createSubscription(registration(b, Map.of()));
        assertThrows(NoSuchElementException.class, () -> service.getSubscription(sa.subscriptionId()));
        assertThrows(NoSuchElementException.class, () -> service.updateSubscriptionStatus(sa.subscriptionId(), SubscriptionStatus.OFF));
        assertEquals(sb.subscriptionId(), service.listSubscriptions(null, null).get(0).subscriptionId());
        assertEquals(sb.subscriptionId(), service.publishClinicalEvent(event(null, patient)).get(0).subscriptionId());
        FacilityContext.setFacilityId(a);
        assertTrue(service.listDeliveries(null, null).isEmpty());
        assertEquals(sa.subscriptionId(), service.publishClinicalEvent(event(a, patient)).get(0).subscriptionId());
        assertEquals(1, service.listDeliveries(null, null).size());
        assertTrue(service.listDeliveries(sb.subscriptionId(), null).isEmpty());
    }
    @Test void filtersFailClosed() {
        FacilityContext.setFacilityId(a);
        var matched = service.createSubscription(registration(a, Map.of("patientId", patient.toString(), "facilityId", a.toString())));
        service.createSubscription(registration(a, Map.of("mdroClassification", "synthetic")));
        service.createSubscription(registration(a, Map.of("facilityId", b.toString())));
        assertTrue(service.publishClinicalEvent(event(a, null)).isEmpty());
        var records = service.publishClinicalEvent(event(a, patient));
        assertEquals(1, records.size());
        assertEquals(matched.subscriptionId(), records.get(0).subscriptionId());
    }
    @Test void preparationDoesNotClaimDelivery() {
        FacilityContext.setFacilityId(a);
        var sub = service.createSubscription(registration(a, Map.of()));
        var prepared = service.publishClinicalEvent(event(a, patient)).get(0);
        assertEquals("PREPARED_NOT_DELIVERED", prepared.deliveryStatus());
        assertNull(prepared.deliveredAt());
        assertTrue(prepared.hmacSha256Signature().startsWith("sha256="));
        assertEquals(0L, service.getSubscription(sub.subscriptionId()).eventsDeliveredCount());
        assertNull(service.getSubscription(sub.subscriptionId()).lastDeliveredAt());
    }
}
