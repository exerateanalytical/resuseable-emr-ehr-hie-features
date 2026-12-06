package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.opeshealth.healthcore.quickstart.service.PatientMessagingService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatientMessagingAuthorityRegressionTest {
    private static final UUID A = new UUID(0, 301);
    private static final UUID B = new UUID(0, 302);
    private static final UUID P = new UUID(0, 303);
    private final FhirAuditLoggingService audit = mock(FhirAuditLoggingService.class);
    private final PatientMessagingService service = new PatientMessagingService(audit);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private static SendPatientMessageRequest request(UUID facility, boolean override) {
        return new SendPatientMessageRequest(facility, P, MessagingChannel.WHATSAPP,
                MessageTemplateCode.EPI_IMMUNIZATION_RECALL, "fr", "+237670112233",
                Map.of("vaccine", "Yellow Fever"), null, override);
    }

    @Test void missingOrForeignFacilityCannotAuthorizeMessaging() {
        assertThrows(AccessDeniedException.class, () -> service.sendPatientMessage(request(A, false)));
        assertThrows(AccessDeniedException.class, () -> service.listPatientMessages(P));
        assertThrows(AccessDeniedException.class, () -> service.updateDeliveryStatus(P, "DELIVERED"));
        assertThrows(AccessDeniedException.class, () -> service.upsertPatientPreference(
                new PatientMessagingPreference(P, "fr", MessagingChannel.SMS, null, false, Set.of(), Instant.EPOCH)));
        FacilityContext.setFacilityId(A);
        assertThrows(AccessDeniedException.class, () -> service.sendPatientMessage(request(B, false)));
        verifyNoInteractions(audit);
    }

    @Test void noTransportCannotFabricateDeliveryOrOverrideConsent() {
        FacilityContext.setFacilityId(A);
        assertThrows(IllegalStateException.class, () -> service.sendPatientMessage(request(A, false)));
        assertThrows(IllegalStateException.class, () -> service.sendPatientMessage(request(null, true)));
        assertThrows(IllegalStateException.class, () -> service.updateDeliveryStatus(P, "DELIVERED"));
        assertThrows(IllegalStateException.class, () -> service.updateDeliveryStatus(P, null));
        assertThrows(IllegalStateException.class, () -> service.listPatientMessages(P));
        verifyNoInteractions(audit);
    }

    @Test void absentOrEmptyChannelSelectionDoesNotImplyConsent() {
        FacilityContext.setFacilityId(A);
        for (Set<MessagingChannel> channels : java.util.Arrays.<Set<MessagingChannel>>asList(null, Set.of())) {
            var result = service.upsertPatientPreference(new PatientMessagingPreference(
                    P, "fr", MessagingChannel.SMS, null, false, channels, Instant.EPOCH));
            assertTrue(result.allowedChannels().isEmpty());
        }
    }

    @Test void ussdCannotAssertClinicalFactsOrPreferenceChanges() {
        assertFalse(service.handleUssdMenuInteraction(new UssdSessionRequest("synthetic", null, "")).endSession());
        for (String selection : new String[]{"1", "2", "3", "4"}) {
            var result = service.handleUssdMenuInteraction(new UssdSessionRequest("synthetic", null, selection));
            assertTrue(result.endSession());
            assertEquals("END Verified patient service unavailable. Contact your facility.", result.menuText());
        }
    }

    @Test void existingFrenchRecallTemplateStillRenders() {
        assertTrue(PatientMessagingService.renderTemplate(MessageTemplateCode.EPI_IMMUNIZATION_RECALL,
                "fr", Map.of("vaccine", "Yellow Fever")).contains("PEV"));
    }
}
