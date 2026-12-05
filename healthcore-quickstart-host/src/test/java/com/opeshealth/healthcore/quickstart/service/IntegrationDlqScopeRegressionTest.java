package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.util.NoSuchElementException;
import java.util.UUID;

import static com.opeshealth.healthcore.quickstart.service.IntegrationDlqReplayService.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IntegrationDlqScopeRegressionTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private final FhirAuditLoggingService audit = mock(FhirAuditLoggingService.class);
    private final IntegrationDlqReplayService service = new IntegrationDlqReplayService(audit);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void cleanup() { FacilityContext.clear(); }

    private RecordDeadLetterRequest request(UUID facility) {
        return new RecordDeadLetterRequest(facility, IntegrationChannelType.TRANSACTIONAL_OUTBOX,
                "https://example.invalid", "Observation", "synthetic", "synthetic-correlation",
                "{}", 503, "Synthetic unavailable");
    }

    @Test
    void missingAndForeignFacilityAreRejected() {
        assertThrows(AccessDeniedException.class, () -> service.recordDeadLetter(request(null)));
        assertThrows(AccessDeniedException.class, () -> service.recordDeadLetter(request(A)));
        assertThrows(AccessDeniedException.class, () -> service.listDeadLetters(null, null));
        assertThrows(AccessDeniedException.class, () -> service.getDlqHealthSummary());
        assertThrows(AccessDeniedException.class, () -> service.bulkReplayOpenDeadLetters(null, "operator"));
        FacilityContext.setFacilityId(A);
        assertThrows(AccessDeniedException.class, () -> service.recordDeadLetter(request(B)));
        assertEquals(A, service.recordDeadLetter(request(null)).facilityId());
    }

    @Test
    void otherFacilityCannotListReadDismissOrReplayEntries() {
        FacilityContext.setFacilityId(A);
        var first = service.recordDeadLetter(request(A));
        FacilityContext.setFacilityId(B);
        var second = service.recordDeadLetter(request(B));
        assertEquals(java.util.List.of(second), service.listDeadLetters(null, null));
        assertEquals(1, service.getDlqHealthSummary().get("totalTracked"));
        assertEquals(1L, service.getDlqHealthSummary().get("openDeadLetters"));
        assertThrows(NoSuchElementException.class, () -> service.getDeadLetter(first.dlqId()));
        assertThrows(NoSuchElementException.class, () -> service.resolveWithoutReplay(first.dlqId(), "operator", "synthetic"));
        assertThrows(NoSuchElementException.class, () -> service.replayDeadLetter(first.dlqId(), "operator"));
        FacilityContext.setFacilityId(A);
        assertEquals(first, service.getDeadLetter(first.dlqId()));
    }

    @Test
    void unavailableTransportDoesNotInventReceiptOrChangeEvidence() {
        FacilityContext.setFacilityId(A);
        var original = service.recordDeadLetter(request(A));
        var single = assertThrows(ResponseStatusException.class,
                () -> service.replayDeadLetter(original.dlqId(), "operator"));
        var bulk = assertThrows(ResponseStatusException.class,
                () -> service.bulkReplayOpenDeadLetters(null, "operator"));
        assertEquals(503, single.getStatusCode().value());
        assertEquals(503, bulk.getStatusCode().value());
        assertEquals(original, service.getDeadLetter(original.dlqId()));
        assertEquals(0L, service.getDlqHealthSummary().get("replayedDelivered"));
        assertEquals("UNKNOWN_TRANSPORT_UNAVAILABLE", service.getDlqHealthSummary().get("circuitBreakerState"));
        verifyNoInteractions(audit);
    }
}
