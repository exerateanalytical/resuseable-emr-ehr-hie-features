package com.opeshealth.healthcore.quickstart.web;

import com.opeshealth.healthcore.persistence.observability.CorrelationAndPhiGuard;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatientAuditAttributionRegressionTest {
    private static final UUID ACTIVE = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID FOREIGN = UUID.fromString("00000000-0000-0000-0000-000000000202");

    @BeforeEach
    @AfterEach
    void clearContexts() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        MDC.remove(CorrelationAndPhiGuard.MDC_KEY);
    }

    private PatientAuditAspect.HipaaPatientAuditRecord intercept(boolean denied) throws Throwable {
        var req = new MockHttpServletRequest("GET", "/api/v1/patients");
        req.addHeader("X-Actor-Id", "synthetic-spoofed-actor");
        req.addHeader("X-Facility-Id", FOREIGN.toString());
        req.addHeader("X-Correlation-Id", "synthetic-header");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));

        var aspect = new PatientAuditAspect((ClinicalAuditService) null, null);
        var records = new ArrayList<PatientAuditAspect.HipaaPatientAuditRecord>();
        aspect.registerListener(records::add);
        var joinPoint = mock(ProceedingJoinPoint.class);
        var signature = mock(Signature.class);
        when(signature.getName()).thenReturn("searchPatients");
        when(signature.getDeclaringType()).thenReturn(PatientController.class);
        when(joinPoint.getSignature()).thenReturn(signature);
        when(joinPoint.getArgs()).thenReturn(new Object[0]);
        if (denied) {
            var failure = new org.springframework.security.access.AccessDeniedException("synthetic-denial");
            when(joinPoint.proceed()).thenThrow(failure);
            assertSame(failure, assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> aspect.interceptPatientApiRequest(joinPoint)));
        } else {
            when(joinPoint.proceed()).thenReturn("synthetic-result");
            assertEquals("synthetic-result", aspect.interceptPatientApiRequest(joinPoint));
        }
        assertEquals(1, records.size());
        return records.getFirst();
    }

    @Test
    void rejectedUnscopedRequestCannotForgeActorOrFacilityAttribution() throws Throwable {
        var record = intercept(true);
        assertEquals("ANONYMOUS", record.userId());
        assertEquals("UNKNOWN", record.actorRole());
        assertEquals("UNSCOPED", record.facilityKey());
        assertEquals("FAILURE", record.outcome());
    }

    @Test
    void authenticatedContextAndCanonicalCorrelationOverrideCallerHeaders() throws Throwable {
        FacilityContext.setFacilityId(ACTIVE);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("synthetic-authenticated", null,
                        List.of(new SimpleGrantedAuthority("ROLE_CLINICIAN"))));
        MDC.put(CorrelationAndPhiGuard.MDC_KEY, "synthetic-canonical");
        var record = intercept(false);
        assertEquals(ACTIVE.toString(), record.facilityKey());
        assertEquals("synthetic-authenticated", record.userId());
        assertEquals("ROLE_CLINICIAN", record.actorRole());
        assertEquals("synthetic-canonical", record.correlationId());
        assertEquals("SUCCESS", record.outcome());
    }

    @Test
    void anonymousAndUnauthenticatedTokensCannotSupplyActorOrRole() throws Throwable {
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("synthetic-key", "synthetic-anonymous",
                        List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        var anonymous = intercept(true);
        assertEquals("ANONYMOUS", anonymous.userId());
        assertEquals("UNKNOWN", anonymous.actorRole());

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("synthetic-unverified", null));
        var unverified = intercept(true);
        assertEquals("ANONYMOUS", unverified.userId());
        assertEquals("UNKNOWN", unverified.actorRole());
    }
}
