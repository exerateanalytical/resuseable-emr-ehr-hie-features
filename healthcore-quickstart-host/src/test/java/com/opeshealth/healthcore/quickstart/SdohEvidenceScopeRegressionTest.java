package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.SdohGravityReferralService;
import com.opeshealth.healthcore.quickstart.service.SdohGravityReferralService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SdohEvidenceScopeRegressionTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final SdohGravityReferralService service = new SdohGravityReferralService();

    @BeforeEach
    void reset() { FacilityContext.clear(); }

    @AfterEach
    void cleanup() { FacilityContext.clear(); }

    private SdohScreeningRequest request(UUID facility, SdohRiskLevel risk, String org, String worker, boolean refer) {
        return new SdohScreeningRequest(facility, patient, SdohDomain.FOOD_INSECURITY, risk,
                "Synthetic screening", org, worker, refer);
    }

    @Test
    void missingAndForeignScopeCannotAuthorizeScreeningOrLists() {
        var input = request(owner, SdohRiskLevel.MODERATE_RISK, "Synthetic organization", "TEST-CHW", true);
        assertThrows(AccessDeniedException.class, () -> service.evaluateSdohScreening(input));
        assertThrows(AccessDeniedException.class, () -> service.listPatientScreenings(patient));
        assertThrows(AccessDeniedException.class, () -> service.listPatientReferrals(null));
        FacilityContext.setFacilityId(other);
        assertThrows(AccessDeniedException.class, () -> service.evaluateSdohScreening(input));
        assertTrue(service.listPatientScreenings(patient).isEmpty());
        assertTrue(service.listPatientReferrals(null).isEmpty());
    }

    @Test
    void scopedHistoryAndReferralMutationRejectForeignInstitutions() {
        FacilityContext.setFacilityId(owner);
        var result = service.evaluateSdohScreening(request(null, SdohRiskLevel.MODERATE_RISK,
                "Synthetic organization", "TEST-CHW", true));
        assertEquals(owner, result.facilityId());
        assertEquals(1, service.listPatientScreenings(patient).size());
        assertEquals(1, service.listPatientReferrals(null).size());
        var update = new ReferralStatusUpdateRequest(ReferralLoopStatus.ACCEPTED_BY_CHW, null, null);
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.updateReferralStatus(result.closedLoopReferralId(), update));
        FacilityContext.setFacilityId(other);
        assertTrue(service.listPatientScreenings(patient).isEmpty());
        assertTrue(service.listPatientReferrals(patient).isEmpty());
        assertTrue(service.listPatientReferrals(null).isEmpty());
        assertThrows(NoSuchElementException.class, () -> service.updateReferralStatus(result.closedLoopReferralId(), update));
        FacilityContext.setFacilityId(owner);
        assertEquals(ReferralLoopStatus.ISSUED, service.listPatientReferrals(patient).getFirst().status());
        assertEquals(ReferralLoopStatus.ACCEPTED_BY_CHW, service.updateReferralStatus(result.closedLoopReferralId(), update).status());
    }

    @Test
    void missingRiskOrReferralRecipientsCannotFabricateEvidence() {
        FacilityContext.setFacilityId(owner);
        assertThrows(IllegalArgumentException.class, () -> service.evaluateSdohScreening(request(null, null, null, null, false)));
        assertThrows(IllegalArgumentException.class, () -> service.evaluateSdohScreening(request(null, SdohRiskLevel.MODERATE_RISK, null, "TEST-CHW", true)));
        assertThrows(IllegalArgumentException.class, () -> service.evaluateSdohScreening(request(null, SdohRiskLevel.MODERATE_RISK, "Synthetic organization", " ", true)));
        assertTrue(service.listPatientScreenings(patient).isEmpty());
        assertTrue(service.listPatientReferrals(null).isEmpty());
        var negative = service.evaluateSdohScreening(request(null, SdohRiskLevel.NO_RISK_IDENTIFIED, null, null, true));
        assertFalse(negative.positiveRiskDetected());
        assertNull(negative.closedLoopReferralId());
        assertNull(negative.generatedIcd10ZCode());
        assertEquals(1, service.listPatientScreenings(patient).size());
    }
}
