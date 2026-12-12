package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.persistence.observability.CorrelationAndPhiGuard;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FhirAuditCorrelationRegressionTest {
    private final FhirAuditLoggingService service = new FhirAuditLoggingService();
    private static final UUID FACILITY = UUID.fromString("00000000-0000-0000-0000-000000000101");

    @BeforeEach
    void setup() {
        FacilityContext.setFacilityId(FACILITY);
        MDC.remove(CorrelationAndPhiGuard.MDC_KEY);
    }

    @AfterEach
    void cleanup() {
        MDC.remove(CorrelationAndPhiGuard.MDC_KEY);
        FacilityContext.clear();
    }

    private FhirAuditLoggingService.FhirAccessAuditCommand command(String correlationId) {
        return new FhirAuditLoggingService.FhirAccessAuditCommand(
                FACILITY.toString(), "synthetic-actor", "TEST", "READ", "Resource",
                "synthetic-resource", null, "GET", "/synthetic", "internal",
                correlationId, "SUCCESS", 0L, null);
    }

    @Test
    void bothEntryPointsPreserveRequestCorrelation() {
        MDC.put(CorrelationAndPhiGuard.MDC_KEY, "synthetic-request-001");
        var direct = service.recordFhirResourceAccess("READ", "Resource",
                "synthetic-resource", null, "SUCCESS", null);
        var commandEvent = service.recordFhirAccess(command(null));
        for (var event : java.util.List.of(direct, commandEvent)) {
            assertEquals("synthetic-request-001", event.correlationId());
            assertEquals("synthetic-request-001",
                    service.getAuditLogEntityById(event.id()).getCorrelationId());
        }
    }

    @Test
    void explicitCorrelationRemainsAuthoritativeForCommand() {
        MDC.put(CorrelationAndPhiGuard.MDC_KEY, "synthetic-request-001");
        assertEquals("synthetic-command-002",
                service.recordFhirAccess(command("synthetic-command-002")).correlationId());
    }

    @Test
    void missingOrBlankRequestCorrelationGeneratesUuid() {
        for (String value : new String[]{null, " "}) {
            if (value == null) MDC.remove(CorrelationAndPhiGuard.MDC_KEY);
            else MDC.put(CorrelationAndPhiGuard.MDC_KEY, value);
            var direct = service.recordFhirResourceAccess("READ", "Resource",
                    "synthetic-resource", null, "SUCCESS", null);
            var commandEvent = service.recordFhirAccess(command(null));
            assertDoesNotThrow(() -> { UUID.fromString(direct.correlationId()); });
            assertDoesNotThrow(() -> { UUID.fromString(commandEvent.correlationId()); });
            assertNotEquals(direct.correlationId(), commandEvent.correlationId());
        }
    }
}
