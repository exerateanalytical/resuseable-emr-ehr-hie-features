package com.opeshealth.healthcore.quickstart.web;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.security.tenant.FacilityTenantInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class IdentityMatchingFacilityScopeRegressionTest {
    private static final UUID A = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-000000000002");

    @AfterEach
    void clearContext() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void missingScopeFailsClosedEvenWithSuppliedFacility() {
        denied(null, null);
        denied(A, null);
        denied(null, A);
        denied(A, A);
    }

    @Test
    void matchingAssertionsUseOnlyVerifiedFacility() throws Exception {
        authenticate();
        var req = new MockHttpServletRequest("POST", "/api/v1/identity-matching/$match");
        var res = new MockHttpServletResponse();
        var invoked = new java.util.concurrent.atomic.AtomicBoolean();
        new FacilityTenantInterceptor().doFilter(req, res, (request, response) -> {
            invoked.set(true);
            assertEquals(A, IdentityMatchingController.requireMatchFacility(null, null));
            assertEquals(A, IdentityMatchingController.requireMatchFacility(A, null));
            assertEquals(A, IdentityMatchingController.requireMatchFacility(null, A));
            assertEquals(A, IdentityMatchingController.requireMatchFacility(A, A));
            denied(B, A);
            denied(A, B);
            denied(B, B);
        });
        assertTrue(invoked.get());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test
    void forgedFacilityHeaderNeverReachesMatchScope() throws Exception {
        authenticate();
        var req = new MockHttpServletRequest("POST", "/api/v1/fhir/Patient/$match");
        req.addHeader(FacilityTenantInterceptor.HEADER_FACILITY_ID, B.toString());
        var res = new MockHttpServletResponse();
        new FacilityTenantInterceptor().doFilter(req, res, (request, response) ->
                fail("Unauthorised request reached the matching controller"));
        assertEquals(403, res.getStatus());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test
    void rejectedBodyScopeClearsThreadContext() {
        authenticate();
        var req = new MockHttpServletRequest("POST", "/api/v1/identity-matching/$match");
        var res = new MockHttpServletResponse();
        var error = assertThrows(ResponseStatusException.class, () ->
                new FacilityTenantInterceptor().doFilter(req, res, (request, response) ->
                        IdentityMatchingController.requireMatchFacility(B, null)));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    private static void denied(UUID body, UUID header) {
        var error = assertThrows(ResponseStatusException.class, () ->
                IdentityMatchingController.requireMatchFacility(body, header));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
    }

    private static void authenticate() {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("synthetic-test-token")
                .header("alg", "RS256")
                .subject("synthetic-practitioner")
                .claim("facility_id", A.toString())
                .issuedAt(now.minusSeconds(10))
                .expiresAt(now.plusSeconds(60))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
    }
}
