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
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class BulkExportFacilityScopeRegressionTest {
    private static final UUID FACILITY = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("20000000-0000-4000-8000-000000000002");

    @AfterEach
    void clearContext() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void missingContextCannotBeReplacedByParameterOrHeader() {
        assertForbidden(null, null);
        assertForbidden(FACILITY, null);
        assertForbidden(null, FACILITY);
        assertForbidden(FACILITY, FACILITY);
    }

    @Test
    void verifiedFacilityAllowsMatchingAssertionsOnly() throws Exception {
        authenticate(FACILITY);
        var request = new MockHttpServletRequest("GET", "/api/v1/fhir/Patient/$export");
        request.addHeader(FacilityTenantInterceptor.HEADER_FACILITY_ID, FACILITY.toString());
        var response = new MockHttpServletResponse();
        var invoked = new AtomicBoolean();
        new FacilityTenantInterceptor().doFilter(request, response, (req, res) -> {
            invoked.set(true);
            assertEquals(FACILITY, FhirBulkDataExportController.resolveFacilityId(null, null));
            assertEquals(FACILITY, FhirBulkDataExportController.resolveFacilityId(FACILITY, FACILITY));
            assertForbidden(OTHER, FACILITY);
            assertForbidden(FACILITY, OTHER);
            assertForbidden(OTHER, OTHER);
        });
        assertTrue(invoked.get());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test
    void forgedHeaderRejectedBeforeController() throws Exception {
        authenticate(FACILITY);
        var request = new MockHttpServletRequest("GET", "/api/v1/fhir/Patient/$export");
        request.addHeader(FacilityTenantInterceptor.HEADER_FACILITY_ID, OTHER.toString());
        var response = new MockHttpServletResponse();
        new FacilityTenantInterceptor().doFilter(request, response, (req, res) ->
                fail("Unauthorised request reached the controller"));
        assertEquals(403, response.getStatus());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test
    void filterClearsScopeAfterRejectedParameter() throws Exception {
        authenticate(FACILITY);
        var request = new MockHttpServletRequest("GET", "/api/v1/fhir/Patient/$export");
        var response = new MockHttpServletResponse();
        assertThrows(ResponseStatusException.class, () ->
                new FacilityTenantInterceptor().doFilter(request, response, (req, res) ->
                        FhirBulkDataExportController.resolveFacilityId(OTHER, null)));
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    private static void assertForbidden(UUID parameter, UUID header) {
        var error = assertThrows(ResponseStatusException.class, () ->
                FhirBulkDataExportController.resolveFacilityId(parameter, header));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
    }

    private static void authenticate(UUID facility) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("synthetic-test-token")
                .header("alg", "RS256")
                .subject("synthetic-practitioner")
                .claim("facility_id", facility.toString())
                .issuedAt(now.minusSeconds(10))
                .expiresAt(now.plusSeconds(60))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, java.util.List.of()));
    }
}
