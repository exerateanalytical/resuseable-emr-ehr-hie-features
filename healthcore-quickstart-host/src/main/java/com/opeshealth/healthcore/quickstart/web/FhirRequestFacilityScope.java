package com.opeshealth.healthcore.quickstart.web;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

/** Request identifiers are assertions, not authority to switch institutions. */
final class FhirRequestFacilityScope {
    private FhirRequestFacilityScope() {}

    static UUID require(UUID query, UUID header) {
        UUID active = FacilityContext.getFacilityId().orElseThrow(() ->
                new AccessDeniedException("Active facility context required"));
        if ((query != null && !active.equals(query))
                || (header != null && !active.equals(header))) {
            throw new AccessDeniedException("Requested facility does not match active facility context");
        }
        return active;
    }
}
