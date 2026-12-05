package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.hie.domain.HieEntities.FhirSubscriptionEntity;
import com.opeshealth.healthcore.hie.service.HieInteropService;
import com.opeshealth.healthcore.hie.service.HieInteropService.FhirSubscriptionRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.FhirHieStarter.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FhirHieStarterTest {

    @AfterEach
    void tearDown() {
        FacilityContext.clear();
    }

    @Test
    void delegatesCapabilityStatementIpsExportAndSubscriptionHealth() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);

        HieInteropService hie = mock(HieInteropService.class);
        FhirSubscriptionRepository subRepo = mock(FhirSubscriptionRepository.class);
        when(hie.generateCapabilityStatementJson()).thenReturn("{\"resourceType\":\"CapabilityStatement\"}");
        UUID patId = UUID.randomUUID();
        when(hie.generateIpsSummaryBundle(patId)).thenReturn("{\"resourceType\":\"Bundle\"}");

        FhirSubscriptionEntity active = new FhirSubscriptionEntity();
        active.setFacilityId(facId);
        active.setStatus("ACTIVE");
        active.setCriteria("DiagnosticReport?status=final");
        active.setEndpointUrl("https://example.invalid/hooks?token=synthetic-marker");
        FhirSubscriptionEntity inactive = new FhirSubscriptionEntity();
        inactive.setFacilityId(facId);
        inactive.setStatus("OFF");
        inactive.setCriteria("Observation");
        when(subRepo.findByFacilityId(facId)).thenReturn(List.of(active, inactive));

        FhirHieExchangeGatewayService service = new FhirHieExchangeGatewayService(hie, subRepo);
        assertTrue(service.buildFhirR4CapabilityStatementJson().contains("CapabilityStatement"));
        assertTrue(service.exportPatientEverythingBundle(patId).contains("Bundle"));

        SubscriptionChannelHealth health = service.getSubscriptionChannelHealth();
        assertEquals(2, health.totalRegisteredSubscriptions());
        assertEquals(1, health.activeSubscriptions());
        assertEquals(List.of("DiagnosticReport?status=final"), health.subscribedCriteriaList());
        assertFalse(health.toString().contains("synthetic-marker"));
    }

    @Test
    void missingFacilityDeniedBeforeRepositoryAccess() {
        FhirSubscriptionRepository subRepo = mock(FhirSubscriptionRepository.class);
        FhirHieExchangeGatewayService service =
                new FhirHieExchangeGatewayService(mock(HieInteropService.class), subRepo);
        FacilityContext.clear();

        assertThrows(AccessDeniedException.class, service::getSubscriptionChannelHealth);
        verifyNoInteractions(subRepo);
    }

    @Test
    void rejectsForeignOrUnscopedSubscriptionsEvenWhenInactive() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);
        FhirSubscriptionRepository subRepo = mock(FhirSubscriptionRepository.class);
        FhirHieExchangeGatewayService service =
                new FhirHieExchangeGatewayService(mock(HieInteropService.class), subRepo);
        FhirSubscriptionEntity foreign = new FhirSubscriptionEntity();
        foreign.setFacilityId(UUID.randomUUID());
        foreign.setStatus("OFF");
        FhirSubscriptionEntity unscoped = new FhirSubscriptionEntity();

        when(subRepo.findByFacilityId(facId)).thenReturn(List.of(foreign), List.of(unscoped));
        assertThrows(AccessDeniedException.class, service::getSubscriptionChannelHealth);
        assertThrows(AccessDeniedException.class, service::getSubscriptionChannelHealth);
        verify(subRepo, times(2)).findByFacilityId(facId);
    }

    @Test
    void rejectsDuplicateSubscriptionIdentity() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);
        FhirSubscriptionRepository subRepo = mock(FhirSubscriptionRepository.class);
        FhirHieExchangeGatewayService service =
                new FhirHieExchangeGatewayService(mock(HieInteropService.class), subRepo);
        FhirSubscriptionEntity active = new FhirSubscriptionEntity();
        active.setFacilityId(facId);
        active.setStatus("ACTIVE");
        active.setCriteria("Observation");
        when(subRepo.findByFacilityId(facId)).thenReturn(List.of(active, active));

        assertThrows(IllegalStateException.class, service::getSubscriptionChannelHealth);
    }
}
