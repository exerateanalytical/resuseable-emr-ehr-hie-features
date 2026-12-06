package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

import static com.opeshealth.healthcore.quickstart.service.FhirConsentEnforcementService.*;
import static org.junit.jupiter.api.Assertions.*;

class FhirConsentScopeRegressionTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final UUID PATIENT = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final String ACTOR = "synthetic-clinician";
    private final FhirConsentEnforcementService service = new FhirConsentEnforcementService();

    @BeforeEach
    void setup() { FacilityContext.clear(); }

    @AfterEach
    void cleanup() { FacilityContext.clear(); }

    private ConsentDirectiveRequest directive(UUID facility, ConsentProvisionType type,
            Set<String> actors, Set<String> purposes, Instant from, Instant until) {
        return new ConsentDirectiveRequest(facility, PATIENT, type, Set.of(SensitivityCategory.HIV),
                actors, purposes, from, until, null);
    }

    private ConsentDirectiveRequest current(UUID facility, ConsentProvisionType type, Set<String> actors) {
        Instant now = Instant.now();
        return directive(facility, type, actors, Set.of("TREAT"), now.minusSeconds(60), now.plusSeconds(600));
    }

    private BreakTheGlassRequest emergency(UUID facility) {
        return new BreakTheGlassRequest(facility, PATIENT, ACTOR, "ROLE_PHYSICIAN",
                "Synthetic emergency justification", Set.of(SensitivityCategory.HIV), 15);
    }

    private int permitted(String actor, String purpose, String token) {
        return service.evaluateSegmentedAccess(PATIENT, actor, purpose, token,
                List.of(new ClinicalSegmentItem("synthetic-item", "Observation", "synthetic",
                        SensitivityCategory.HIV, ConfidentialityLevel.V))).permittedItemsCount();
    }

    @Test
    void absentAndForeignFacilityCannotRegisterOrIssueEmergencyToken() {
        assertThrows(AccessDeniedException.class, () -> service.registerConsentDirective(current(A, ConsentProvisionType.PERMIT, Set.of(ACTOR))));
        assertThrows(AccessDeniedException.class, () -> service.invokeBreakTheGlass(emergency(A)));
        assertThrows(AccessDeniedException.class, () -> service.listPatientConsents(PATIENT));
        FacilityContext.setFacilityId(A);
        assertThrows(AccessDeniedException.class, () -> service.registerConsentDirective(current(B, ConsentProvisionType.PERMIT, Set.of(ACTOR))));
        assertThrows(AccessDeniedException.class, () -> service.invokeBreakTheGlass(emergency(B)));
        assertEquals(A, service.registerConsentDirective(current(null, ConsentProvisionType.PERMIT, Set.of(ACTOR))).facilityId());
    }

    @Test
    void foreignFacilityCannotReadReplaceOrUseConsentOrEmergencySession() {
        FacilityContext.setFacilityId(A);
        var consent = service.registerConsentDirective(current(A, ConsentProvisionType.PERMIT, Set.of(ACTOR)));
        var session = service.invokeBreakTheGlass(emergency(A));
        assertEquals(1, permitted(ACTOR, "TREAT", null));
        FacilityContext.setFacilityId(B);
        assertTrue(service.listPatientConsents(PATIENT).isEmpty());
        assertThrows(NoSuchElementException.class, () -> service.getConsentById(consent.consentId()));
        assertThrows(AccessDeniedException.class, () -> service.updateConsentDirective(consent));
        assertNull(service.validateBreakTheGlassToken(PATIENT, session.emergencyToken()));
        assertThrows(NoSuchElementException.class, () -> service.revokeBreakTheGlassToken(session.emergencyToken()));
        assertEquals(0, permitted(ACTOR, "TREAT", session.emergencyToken()));
        FacilityContext.setFacilityId(A);
        assertEquals(consent, service.getConsentById(consent.consentId()));
        assertNotNull(service.validateBreakTheGlassToken(PATIENT, session.emergencyToken()));
    }

    @Test
    void denialForListedActorOverridesPermitInBothRegistrationOrders() {
        FacilityContext.setFacilityId(A);
        service.registerConsentDirective(current(A, ConsentProvisionType.PERMIT, Set.of(ACTOR)));
        assertEquals(1, permitted(ACTOR, "TREAT", null));
        service.registerConsentDirective(current(A, ConsentProvisionType.DENY, Set.of(ACTOR)));
        assertEquals(0, permitted(ACTOR, "TREAT", null));
        var reversed = new FhirConsentEnforcementService();
        reversed.registerConsentDirective(current(A, ConsentProvisionType.DENY, Set.of(ACTOR)));
        reversed.registerConsentDirective(current(A, ConsentProvisionType.PERMIT, Set.of(ACTOR)));
        assertEquals(0, reversed.evaluateSegmentedAccess(PATIENT, ACTOR, "TREAT", null,
                List.of(new ClinicalSegmentItem("synthetic-item", "Observation", "synthetic",
                        SensitivityCategory.HIV, ConfidentialityLevel.V))).permittedItemsCount());
    }

    @Test
    void futureExpiredAndWrongPurposePermitsCannotGrantAccess() {
        FacilityContext.setFacilityId(A);
        Instant now = Instant.now();
        service.registerConsentDirective(directive(A, ConsentProvisionType.PERMIT, Set.of(ACTOR), Set.of("TREAT"),
                now.plusSeconds(600), now.plusSeconds(1200)));
        service.registerConsentDirective(directive(A, ConsentProvisionType.PERMIT, Set.of(ACTOR), Set.of("TREAT"),
                now.minusSeconds(1200), now.minusSeconds(600)));
        service.registerConsentDirective(current(A, ConsentProvisionType.PERMIT, Set.of()));
        assertEquals(0, permitted(ACTOR, "TREAT", null));
        service.registerConsentDirective(current(A, ConsentProvisionType.PERMIT, Set.of(ACTOR)));
        assertEquals(0, permitted(ACTOR, "RESEARCH", null));
        assertEquals(0, permitted("other-synthetic-clinician", "TREAT", null));
        assertEquals(1, permitted(ACTOR, "TREAT", null));
        assertThrows(IllegalArgumentException.class, () -> service.registerConsentDirective(
                directive(A, ConsentProvisionType.PERMIT, Set.of(ACTOR), Set.of("TREAT"), now, now)));
    }

    @Test
    void emergencyEvaluationRejectsDifferentClaimedActorAndRevocationTakesEffect() {
        FacilityContext.setFacilityId(A);
        var session = service.invokeBreakTheGlass(emergency(A));
        assertEquals(0, permitted("other-synthetic-clinician", "ETREAT", session.emergencyToken()));
        assertEquals(1, permitted(ACTOR, "ETREAT", session.emergencyToken()));
        service.revokeBreakTheGlassToken(session.emergencyToken());
        assertEquals(0, permitted(ACTOR, "ETREAT", session.emergencyToken()));
    }
}
