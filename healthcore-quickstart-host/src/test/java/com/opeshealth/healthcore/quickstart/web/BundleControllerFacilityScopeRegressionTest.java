package com.opeshealth.healthcore.quickstart.web;

import com.opeshealth.healthcore.quickstart.service.BundleService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.hl7.fhir.r4.model.Bundle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BundleControllerFacilityScopeRegressionTest {
    private static final UUID ACTIVE = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final String INPUT = "{}";
    private final BundleService service = mock(BundleService.class);
    private final BundleController controller = new BundleController(service);

    @BeforeEach
    void reset() { FacilityContext.clear(); }

    @AfterEach
    void clear() { FacilityContext.clear(); }

    @Test
    void absentContextRejectsAllCallerSuppliedFacilityCombinations() {
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(null, null, INPUT));
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(ACTIVE, null, INPUT));
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(null, ACTIVE, INPUT));
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(ACTIVE, ACTIVE, INPUT));
        verifyNoInteractions(service);
    }

    @Test
    void eitherForeignInputRejectsEvenWhenOtherInputMatches() {
        FacilityContext.setFacilityId(ACTIVE);
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(FOREIGN, null, INPUT));
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(null, FOREIGN, INPUT));
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(ACTIVE, FOREIGN, INPUT));
        assertThrows(AccessDeniedException.class, () -> controller.processBundle(FOREIGN, ACTIVE, INPUT));
        verifyNoInteractions(service);
    }

    @Test
    void matchingOrOmittedInputsPassOnlyActiveScopeAndPreserveResponse() {
        FacilityContext.setFacilityId(ACTIVE);
        Bundle response = new Bundle();
        when(service.processBundleWithSummary(ACTIVE, INPUT))
                .thenReturn(new BundleService.BundleExecutionResult(response, 1, "warning"));
        when(service.encodeFhirResource(response)).thenReturn("{}");
        for (UUID query : new UUID[]{null, ACTIVE}) {
            for (UUID header : new UUID[]{null, ACTIVE}) {
                var result = controller.processBundle(query, header, INPUT);
                assertEquals(200, result.getStatusCode().value());
                assertEquals("{}", result.getBody());
                assertEquals("1", result.getHeaders().getFirst("X-CDS-Hooks-Alert-Count"));
                assertEquals("warning", result.getHeaders().getFirst("X-CDS-Hooks-Max-Indicator"));
            }
        }
        verify(service, times(4)).processBundleWithSummary(ACTIVE, INPUT);
        verify(service, times(4)).encodeFhirResource(response);
        verifyNoMoreInteractions(service);
    }
}
