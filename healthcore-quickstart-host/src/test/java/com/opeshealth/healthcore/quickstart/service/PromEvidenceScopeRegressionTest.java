package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static com.opeshealth.healthcore.quickstart.service.PromQuestionnaireEngineService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PromEvidenceScopeRegressionTest {
    private static final UUID A = new UUID(0, 201);
    private static final UUID B = new UUID(0, 202);
    private static final UUID P = new UUID(0, 203);
    private final ObservationService observations = mock(ObservationService.class);
    private final FhirSubscriptionTopicService subscriptions = mock(FhirSubscriptionTopicService.class);
    private final PromQuestionnaireEngineService service =
            new PromQuestionnaireEngineService(observations, subscriptions, null);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private static Map<String, Integer> complete() {
        Map<String, Integer> values = new HashMap<>();
        for (int i = 1; i <= 9; i++) values.put("q" + i, 0);
        return values;
    }

    private static PromSubmissionRequest request(UUID facility, Map<String, Integer> answers) {
        return new PromSubmissionRequest(facility, P, null, PromInstrumentCode.PHQ_9, answers);
    }

    @Test void callerCannotEstablishOrSwitchFacility() {
        assertThrows(AccessDeniedException.class, () -> service.submitAndScoreQuestionnaire(request(A, complete())));
        assertThrows(AccessDeniedException.class, () -> service.listPatientPromAssessments(P));
        FacilityContext.setFacilityId(A);
        assertThrows(AccessDeniedException.class, () -> service.submitAndScoreQuestionnaire(request(B, complete())));
        verifyNoInteractions(observations, subscriptions);
    }

    @Test void incompleteOrUnknownLinkIdsCannotProduceEvidence() {
        FacilityContext.setFacilityId(A);
        var missing = complete();
        missing.remove("q9");
        assertThrows(IllegalArgumentException.class, () -> service.submitAndScoreQuestionnaire(request(A, missing)));
        missing.put("unexpected", 0);
        assertThrows(IllegalArgumentException.class, () -> service.submitAndScoreQuestionnaire(request(A, missing)));
        var extra = complete();
        extra.put("item9", 1);
        assertThrows(IllegalArgumentException.class, () -> service.submitAndScoreQuestionnaire(request(A, extra)));
        assertTrue(service.listPatientPromAssessments(P).isEmpty());
        verifyNoInteractions(observations, subscriptions);
    }

    @Test void outOfRangeOrNullAnswersCannotProduceEvidence() {
        FacilityContext.setFacilityId(A);
        var invalid = complete();
        invalid.put("q9", 4);
        assertThrows(IllegalArgumentException.class, () -> service.submitAndScoreQuestionnaire(request(A, invalid)));
        invalid.put("q9", null);
        assertThrows(IllegalArgumentException.class, () -> service.submitAndScoreQuestionnaire(request(A, invalid)));
        verifyNoInteractions(observations, subscriptions);
    }

    @Test void completeZeroAndPositiveRiskRemainDistinctAndFacilityScoped() {
        var inMemory = new PromQuestionnaireEngineService(null);
        FacilityContext.setFacilityId(A);
        var zero = inMemory.submitAndScoreQuestionnaire(request(null, complete()));
        assertEquals(A, zero.facilityId());
        assertEquals(0, zero.normalizedScore());
        assertFalse(zero.suicideOrSelfHarmRiskFlagged());
        var risk = complete();
        risk.put("q9", 1);
        assertTrue(inMemory.submitAndScoreQuestionnaire(request(A, risk)).suicideOrSelfHarmRiskFlagged());
        FacilityContext.setFacilityId(B);
        assertTrue(inMemory.listPatientPromAssessments(P).isEmpty());
        FacilityContext.setFacilityId(A);
        assertEquals(2, inMemory.listPatientPromAssessments(P).size());
    }
}
