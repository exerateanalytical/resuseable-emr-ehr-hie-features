package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static com.opeshealth.healthcore.quickstart.service.PriorAuthAndEligibilityService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PriorAuthAuthorityRegressionTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final UUID PATIENT = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private final FhirAuditLoggingService audit = mock(FhirAuditLoggingService.class);
    private final PriorAuthAndEligibilityService service = new PriorAuthAndEligibilityService(audit);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void cleanup() { FacilityContext.clear(); }

    private PatientCoveragePlanRequest coverage(UUID facility) {
        return new PatientCoveragePlanRequest(facility, PATIENT, "Synthetic payer", "SYN-001",
                "TEST", new BigDecimal("100000"), BigDecimal.ZERO, 20,
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1));
    }

    private EligibilityCheckRequest eligibility(UUID facility) {
        return new EligibilityCheckRequest(facility, PATIENT, "MRI", new BigDecimal("50000"));
    }

    private PriorAuthSubmissionRequest submission(UUID facility, boolean assertedTherapy) {
        return new PriorAuthSubmissionRequest(facility, PATIENT, "SYN-PROC", "Synthetic procedure",
                "G43.909", "Synthetic clinical justification longer than twelve characters",
                assertedTherapy, new BigDecimal("50000"), "synthetic-clinician");
    }

    private void unavailable(org.junit.jupiter.api.function.Executable call) {
        var failure = assertThrows(ResponseStatusException.class, call);
        assertEquals(503, failure.getStatusCode().value());
        assertTrue(failure.getReason().contains("no coverage or authorization decision"));
    }

    @Test
    void missingAndForeignFacilityRejectedBeforePayerOperation() {
        assertThrows(AccessDeniedException.class, () -> service.registerPatientCoverage(coverage(A)));
        assertThrows(AccessDeniedException.class, () -> service.verifyCoverageEligibility(eligibility(null)));
        assertThrows(AccessDeniedException.class, () -> service.submitPriorAuthorization(submission(A, true)));
        assertThrows(AccessDeniedException.class, () -> service.listPatientPriorAuthorizations(PATIENT));
        FacilityContext.setFacilityId(A);
        assertThrows(AccessDeniedException.class, () -> service.registerPatientCoverage(coverage(B)));
        assertThrows(AccessDeniedException.class, () -> service.verifyCoverageEligibility(eligibility(B)));
        assertThrows(AccessDeniedException.class, () -> service.submitPriorAuthorization(submission(B, true)));
        verifyNoInteractions(audit);
    }

    @Test
    void missingCoverageAndCallerRegisteredPlanNeverBecomeVerifiedCoverage() {
        FacilityContext.setFacilityId(A);
        unavailable(() -> service.verifyCoverageEligibility(eligibility(A)));
        unavailable(() -> service.registerPatientCoverage(coverage(A)));
        unavailable(() -> service.verifyCoverageEligibility(eligibility(null)));
        FacilityContext.setFacilityId(B);
        unavailable(() -> service.verifyCoverageEligibility(eligibility(B)));
        verifyNoInteractions(audit);
    }

    @Test
    void callerAssertionsCannotGenerateApprovalDenialOrSubmissionReceipt() {
        FacilityContext.setFacilityId(A);
        unavailable(() -> service.submitPriorAuthorization(submission(A, true)));
        unavailable(() -> service.submitPriorAuthorization(submission(A, false)));
        unavailable(() -> service.submitPriorAuthorization(submission(null, true)));
        unavailable(() -> service.listPatientPriorAuthorizations(PATIENT));
        verifyNoInteractions(audit);
    }
}
