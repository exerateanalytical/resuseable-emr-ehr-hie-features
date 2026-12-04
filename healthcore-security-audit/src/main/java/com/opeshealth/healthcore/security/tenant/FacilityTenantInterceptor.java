/*
 * =============================================================================
 * Opes HealthCore SDK — Multi-Facility Tenant Propagation Servlet Filter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.security.tenant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * The facility claim must originate in an authenticated JWT. A request header is
 * only a matching assertion, never a grant. Delegated facility selection requires
 * a separately verified membership authorizer and is intentionally not enabled here.
 */
public class FacilityTenantInterceptor extends OncePerRequestFilter {
    public static final String HEADER_FACILITY_ID = "X-Facility-Id";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        FacilityContext.clear();
        try {
            UUID resolved;
            try {
                resolved = resolveFacilityId(request);
            } catch (IllegalArgumentException ex) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN, "Invalid or unauthorised facility scope");
                return;
            }
            if (resolved != null) FacilityContext.setFacilityId(resolved);
            filterChain.doFilter(request, response);
        } finally {
            FacilityContext.clear();
        }
    }

    private UUID resolveFacilityId(HttpServletRequest request) {
        UUID facility = null;
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof Jwt jwt) {
            Object claim = jwt.getClaims().get("facility_id");
            if (claim != null) {
                if (!(claim instanceof String value)) throw new IllegalArgumentException("Invalid facility claim");
                facility = parseUuid(value);
            }
        }
        String header = request.getHeader(HEADER_FACILITY_ID);
        if (header != null && (facility == null || !facility.equals(parseUuid(header)))) {
            throw new IllegalArgumentException("Header is not authorised");
        }
        return facility;
    }

    private static UUID parseUuid(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw new IllegalArgumentException("Invalid facility UUID");
        }
        return UUID.fromString(value);
    }
}
