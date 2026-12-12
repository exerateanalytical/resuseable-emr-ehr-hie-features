package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.FhirAuditLoggingService;
import com.opeshealth.healthcore.quickstart.service.PayerClearinghouseService;
import com.opeshealth.healthcore.quickstart.service.PayerClearinghouseService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PayerClearinghouseAuthorityRegressionTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID foreign = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final UUID claim = UUID.randomUUID();
    private final FhirAuditLoggingService audit = mock(FhirAuditLoggingService.class);
    private final PayerClearinghouseService service = new PayerClearinghouseService(audit);

    @AfterEach
    void clearContext() {
        FacilityContext.clear();
    }

    private ClaimSubmissionRequest submission(UUID scope, int units, long charge) {
        return new ClaimSubmissionRequest(scope, patient, "SYNTHETIC-PAYER", "SYNTHETIC-MEMBER",
                "837P", "SYNTHETIC-LICENSE", LocalDate.of(2026, 1, 1), List.of("I10"),
                List.of(new ClaimServiceLine("SYNTHETIC-CODE", "Synthetic service", units, charge)), "XAF");
    }

    private Edi835RemittanceRequest remittance(long amount, String status) {
        return new Edi835RemittanceRequest(claim, "SYNTHETIC-TRACE", amount, 0L, "96", null, status);
    }

    private ClaimAppealRequest appeal() {
        return new ClaimAppealRequest("synthetic-actor", "Synthetic supporting evidence", List.of());
    }

    private void unavailable(org.junit.jupiter.api.function.Executable call) {
        assertEquals(503, assertThrows(ResponseStatusException.class, call).getStatusCode().value());
    }

    @Test
    void absentContextCannotBeEstablishedByCallerOrClaimId() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.scrubAndSubmitClaim(submission(facility, 1, 100)));
        assertThrows(AccessDeniedException.class, () -> service.scrubAndSubmitClaim(submission(null, 1, 100)));
        assertThrows(AccessDeniedException.class, () -> service.reconcileEdi835Remittance(remittance(100, "PAID")));
        assertThrows(AccessDeniedException.class, () -> service.fileDenialAppeal(claim, appeal()));
        assertThrows(AccessDeniedException.class, () -> service.listClaimsByStatus(null));
        verifyNoInteractions(audit);
    }

    @Test
    void foreignScopeCannotSubmitAndValidScopeCannotInventReceipt() {
        FacilityContext.setFacilityId(facility);
        assertThrows(AccessDeniedException.class, () -> service.scrubAndSubmitClaim(submission(foreign, 1, 100)));
        unavailable(() -> service.scrubAndSubmitClaim(submission(facility, 1, 100)));
        unavailable(() -> service.scrubAndSubmitClaim(submission(null, 1, 100)));
        unavailable(() -> service.scrubAndSubmitClaim(submission(facility, Integer.MAX_VALUE, Long.MAX_VALUE)));
        verifyNoInteractions(audit);
    }

    @Test
    void callerAmountsStatusesAndAppealCannotCreateAuthoritativeHistory() {
        FacilityContext.setFacilityId(facility);
        unavailable(() -> service.reconcileEdi835Remittance(remittance(100, "PAID")));
        unavailable(() -> service.reconcileEdi835Remittance(remittance(-100, "DENIED")));
        unavailable(() -> service.fileDenialAppeal(claim, appeal()));
        unavailable(() -> service.listClaimsByStatus("PAID"));
        unavailable(() -> service.listClaimsByStatus(null));
        verifyNoInteractions(audit);
    }
}
