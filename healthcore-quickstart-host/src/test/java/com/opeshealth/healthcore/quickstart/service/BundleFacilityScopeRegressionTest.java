package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.service.PatientService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BundleFacilityScopeRegressionTest {
    private static final UUID FACILITY = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private final PatientService patients = mock(PatientService.class);
    private final PractitionerService practitioners = mock(PractitionerService.class);
    private final EncounterService encounters = mock(EncounterService.class);
    private final ObservationService observations = mock(ObservationService.class);
    private final BundleService service = new BundleService(patients, practitioners, encounters, observations);

    @BeforeEach
    void resetContext() {
        FacilityContext.clear();
    }

    @AfterEach
    void clearContext() {
        FacilityContext.clear();
    }

    @Test
    void absentContextCannotUseImplicitOrExplicitFacility() {
        assertThrows(AccessDeniedException.class, () -> service.processBundleWithSummary(null, ""));
        assertThrows(AccessDeniedException.class, () -> service.processBundle(FACILITY, ""));
        verifyNoInteractions(patients, practitioners, encounters, observations);
    }

    @Test
    void foreignFacilityRejectedBeforeParsingOrResourceAccess() {
        FacilityContext.setFacilityId(FACILITY);
        assertThrows(AccessDeniedException.class, () -> service.processBundleWithSummary(FOREIGN, ""));
        verifyNoInteractions(patients, practitioners, encounters, observations);
    }

    @Test
    void matchingOrOmittedFacilityReachesExistingStrictParser() {
        FacilityContext.setFacilityId(FACILITY);
        assertThrows(IllegalArgumentException.class, () -> service.processBundleWithSummary(FACILITY, ""));
        assertThrows(IllegalArgumentException.class, () -> service.processBundleWithSummary(null, ""));
        verifyNoInteractions(patients, practitioners, encounters, observations);
    }
}
