package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.quickstart.service.ConsentService.AiProcessingConsentRequest;
import com.opeshealth.healthcore.quickstart.service.ConsentService.AiProcessingScope;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.ConsentDirectiveRequest;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.ConsentProvisionType;
import com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.SensitivityCategory;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ConsentFacilityScopeRegressionTest {
    private final UUID facilityA = UUID.randomUUID();
    private final UUID facilityB = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private ConsentService service;

    @BeforeEach
    void setup() {
        FacilityContext.clear();
        service = new ConsentService(mock(FhirAuditLoggingService.class));
    }

    @AfterEach
    void clear() {
        FacilityContext.clear();
    }

    @Test
    void explicitFacilityCannotReplaceMissingOrDifferentTrustedScope() {
        assertThrows(AccessDeniedException.class, () -> service.upsertAiProcessingConsent(request(facilityA, true)));
        FacilityContext.setFacilityId(facilityB);
        assertThrows(AccessDeniedException.class, () -> service.upsertAiProcessingConsent(request(facilityA, true)));
        assertThrows(AccessDeniedException.class, () -> service.revokeAllAiProcessingConsent(facilityA, patient, "synthetic", "test"));
        assertThrows(AccessDeniedException.class, () -> service.setAiProcessingScopeFlag(
                facilityA, patient, AiProcessingScope.ALL_AI_PROCESSING, true, "synthetic", "test"));
        assertTrue(service.getPatientAiProcessingConsent(patient).isEmpty());
    }

    @Test
    void samePatientAcrossFacilitiesHasIndependentAiConsentAndRevocation() {
        FacilityContext.setFacilityId(facilityA);
        var a = service.upsertAiProcessingConsent(request(null, true));
        assertEquals(facilityA, a.facilityId());
        assertTrue(service.isAiProcessingPermitted(patient, AiProcessingScope.ALL_AI_PROCESSING));

        FacilityContext.setFacilityId(facilityB);
        assertTrue(service.getPatientAiProcessingConsent(patient).isEmpty());
        assertFalse(service.isAiProcessingPermitted(patient, AiProcessingScope.ALL_AI_PROCESSING));
        var b = service.upsertAiProcessingConsent(request(null, true));
        assertNotEquals(a.consentRecordId(), b.consentRecordId());
        service.revokeAllAiProcessingConsent(null, patient, "synthetic", "test");
        assertFalse(service.isAiProcessingPermitted(patient, AiProcessingScope.ALL_AI_PROCESSING));

        FacilityContext.setFacilityId(facilityA);
        assertEquals(a.consentRecordId(), service.getPatientAiProcessingConsent(patient).orElseThrow().consentRecordId());
        assertTrue(service.isAiProcessingPermitted(patient, AiProcessingScope.ALL_AI_PROCESSING));
    }

    @Test
    void wrapperDirectiveCacheDoesNotExposeOrRevokeForeignConsent() {
        FacilityContext.setFacilityId(facilityA);
        var directive = service.registerConsentDirective(new ConsentDirectiveRequest(
                facilityA, patient, ConsentProvisionType.PERMIT, Set.of(SensitivityCategory.HIV),
                Set.of("synthetic"), Set.of("TREAT"), null, null, null));
        FacilityContext.setFacilityId(facilityB);
        assertTrue(service.listPatientConsents(patient).isEmpty());
        assertThrows(NoSuchElementException.class, () -> service.getConsentById(directive.consentId()));
        assertThrows(NoSuchElementException.class, () -> service.revokeConsentDirective(directive.consentId(), "synthetic", "test"));
        FacilityContext.setFacilityId(facilityA);
        assertEquals("active", service.getConsentById(directive.consentId()).status());
    }

    @Test
    void unscopedReadsAndEmergencyFlagListingsFailClosed() {
        assertThrows(AccessDeniedException.class, () -> service.getPatientAiProcessingConsent(patient));
        assertThrows(AccessDeniedException.class, () -> service.isAiProcessingPermitted(patient, AiProcessingScope.ALL_AI_PROCESSING));
        assertThrows(AccessDeniedException.class, () -> service.listBreakTheGlassAuditFlags(patient, null));
        assertThrows(AccessDeniedException.class, () -> service.getBreakTheGlassAuditFlag(UUID.randomUUID()));
    }

    private AiProcessingConsentRequest request(UUID facility, boolean allow) {
        return new AiProcessingConsentRequest(facility, patient, allow, Map.of(), "synthetic",
                "TEST", null, null, "synthetic regression");
    }
}
