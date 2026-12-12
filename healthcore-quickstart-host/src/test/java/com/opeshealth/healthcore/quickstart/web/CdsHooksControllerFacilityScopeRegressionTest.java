package com.opeshealth.healthcore.quickstart.web;

import com.opeshealth.healthcore.quickstart.service.CdsHooksService;
import com.opeshealth.healthcore.quickstart.service.CdsHooksService.CdsHookRequest;
import com.opeshealth.healthcore.quickstart.service.CdsHooksService.CdsHookResponse;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CdsHooksControllerFacilityScopeRegressionTest {
    private static final UUID ACTIVE = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final CdsHookRequest REQUEST =
            new CdsHookRequest("patient-view", "synthetic-hook", null, null, Map.of(), Map.of());
    private final CdsHooksService service = mock(CdsHooksService.class);
    private final CdsHooksV2Controller controller = new CdsHooksV2Controller(service);

    private List<Function<UUID, ResponseEntity<CdsHookResponse>>> invocations() {
        return List.of(
                header -> controller.invokeService(CdsHooksService.SERVICE_MEDICATION_SAFETY, header, REQUEST),
                header -> controller.invokePatientCareGaps(header, REQUEST),
                header -> controller.invokeObservationAlerts(header, REQUEST),
                header -> controller.invokeEncounterTriage(header, REQUEST));
    }

    @BeforeEach
    void reset() { FacilityContext.clear(); }

    @AfterEach
    void clear() { FacilityContext.clear(); }

    @Test
    void missingContextRejectsAllFourInvocationRoutesEvenWithHeader() {
        for (var invoke : invocations()) {
            assertThrows(AccessDeniedException.class, () -> invoke.apply(null));
            assertThrows(AccessDeniedException.class, () -> invoke.apply(ACTIVE));
        }
        verifyNoInteractions(service);
    }

    @Test
    void foreignHeaderRejectsAllFourRoutesBeforeClinicalEvaluation() {
        FacilityContext.setFacilityId(ACTIVE);
        for (var invoke : invocations()) {
            assertThrows(AccessDeniedException.class, () -> invoke.apply(FOREIGN));
        }
        verifyNoInteractions(service);
    }

    @Test
    void matchingOrOmittedHeaderForwardsOnlyActiveFacilityAndPreservesResponse() {
        FacilityContext.setFacilityId(ACTIVE);
        CdsHookResponse response = new CdsHookResponse(List.of(), List.of());
        when(service.invokeService(anyString(), same(REQUEST), eq(ACTIVE))).thenReturn(response);
        for (var invoke : invocations()) {
            for (UUID header : new UUID[]{null, ACTIVE}) {
                var result = invoke.apply(header);
                assertEquals(200, result.getStatusCode().value());
                assertSame(response, result.getBody());
            }
        }
        for (String id : List.of(CdsHooksService.SERVICE_MEDICATION_SAFETY,
                CdsHooksService.SERVICE_PATIENT_CARE_GAPS, CdsHooksService.SERVICE_OBSERVATION_ALERTS,
                CdsHooksService.SERVICE_ENCOUNTER_TRIAGE)) {
            verify(service, times(2)).invokeService(id, REQUEST, ACTIVE);
        }
        verifyNoMoreInteractions(service);
    }
}
