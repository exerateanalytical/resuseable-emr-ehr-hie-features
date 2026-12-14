package com.opeshealth.healthcore.security.tenant;

import java.util.UUID;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import static org.junit.jupiter.api.Assertions.*;

class FacilityTenantInterceptorTest {
    private static final UUID A = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    private static final UUID B = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
        FacilityContext.clear();
    }

    private void authenticate(Object facility) {
        var jwt = Jwt.withTokenValue("synthetic-test-token").header("alg", "RS256").subject("test");
        if (facility != null) jwt.claim("facility_id", facility);
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build(), List.of()));
    }

    private void refused(String header) throws Exception {
        var req = new MockHttpServletRequest();
        if (header != null) req.addHeader(FacilityTenantInterceptor.HEADER_FACILITY_ID, header);
        var res = new MockHttpServletResponse();
        var called = new AtomicBoolean();
        new FacilityTenantInterceptor().doFilter(req, res, (a,b) -> called.set(true));
        assertEquals(403, res.getStatus());
        assertFalse(called.get());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test void headerAloneCannotGrantAccess() throws Exception {
        refused(A.toString());
    }
    @Test void authenticatedWithoutFacilityCannotUseHeader() throws Exception {
        authenticate(null);
        refused(A.toString());
    }
    @Test void mismatchedHeaderDenied() throws Exception {
        authenticate(A.toString());
        refused(B.toString());
    }
    @Test void malformedClaimDenied() throws Exception {
        authenticate("1-1-1-1-1");
        refused(null);
    }
    @Test void malformedHeaderDenied() throws Exception {
        authenticate(A.toString());
        refused("not-a-uuid");
    }
    @Test void matchingHeaderAndVerifiedClaimPermitScopedRequest() throws Exception {
        authenticate(A.toString());
        var req = new MockHttpServletRequest();
        req.addHeader(FacilityTenantInterceptor.HEADER_FACILITY_ID, A.toString());
        var called = new AtomicBoolean();
        new FacilityTenantInterceptor().doFilter(req, new MockHttpServletResponse(), (a,b) -> {
            assertEquals(A, FacilityContext.requireFacilityId());
            called.set(true);
        });
        assertTrue(called.get());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }
    @Test void absentCredentialsNeverInheritPriorContext() throws Exception {
        FacilityContext.setFacilityId(B);
        var called = new AtomicBoolean();
        new FacilityTenantInterceptor().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (a,b) -> {
            assertTrue(FacilityContext.getFacilityId().isEmpty());
            called.set(true);
        });
        assertTrue(called.get());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }
}
