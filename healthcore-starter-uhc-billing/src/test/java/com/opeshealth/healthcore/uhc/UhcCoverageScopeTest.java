package com.opeshealth.healthcore.uhc;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.uhc.domain.UhcBillingEntities.CbhiPolicyEntity;
import com.opeshealth.healthcore.uhc.service.UhcBillingService;
import com.opeshealth.healthcore.uhc.service.UhcBillingService.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UhcCoverageScopeTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID beneficiary = UUID.randomUUID();
    private final CbhiPolicyRepository policies = mock(CbhiPolicyRepository.class);
    private final UhcBillingController controller = new UhcBillingController(
            mock(UhcBillingService.class), policies, mock(UhcVoucherRepository.class));

    @BeforeEach
    void clearBefore() {
        FacilityContext.clear();
    }

    @AfterEach
    void clearAfter() {
        FacilityContext.clear();
    }

    @Test
    void missingFacilityFailsBeforeAnyPolicyRead() {
        assertThrows(AccessDeniedException.class, () -> controller.fhirCoverage(beneficiary));
        verifyNoInteractions(policies);
    }

    @Test
    void scopedLookupReturnsOnlyOwnBeneficiaryCoverage() {
        FacilityContext.setFacilityId(facility);
        CbhiPolicyEntity policy = policy(facility, beneficiary, true);
        when(policies.findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary))
                .thenReturn(List.of(policy));
        Map<String, Object> result = controller.fhirCoverage(beneficiary);
        assertEquals("Bundle", result.get("resourceType"));
        assertEquals(1, result.get("total"));
        List<?> entries = (List<?>) result.get("entry");
        assertEquals(1, entries.size());
        Map<?, ?> resource = (Map<?, ?>) ((Map<?, ?>) entries.get(0)).get("resource");
        assertEquals(policy.getId().toString(), resource.get("id"));
        assertEquals(Map.of("reference", "Patient/" + beneficiary), resource.get("beneficiary"));
        verify(policies).findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary);
        verifyNoMoreInteractions(policies);
    }

    @Test
    void noCoverageIsAnEmptyScopedBundleNotAGlobalSearch() {
        FacilityContext.setFacilityId(facility);
        when(policies.findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary))
                .thenReturn(List.of());
        Map<String, Object> result = controller.fhirCoverage(beneficiary);
        assertEquals(0, result.get("total"));
        assertEquals(List.of(), result.get("entry"));
        verify(policies).findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary);
        verifyNoMoreInteractions(policies);
    }

    @Test
    void mixedFacilityEvidenceRejectsEntireResponse() {
        FacilityContext.setFacilityId(facility);
        when(policies.findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary))
                .thenReturn(List.of(policy(facility, beneficiary, true),
                        policy(UUID.randomUUID(), beneficiary, true)));
        assertThrows(AccessDeniedException.class, () -> controller.fhirCoverage(beneficiary));
        verify(policies).findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary);
        verifyNoMoreInteractions(policies);
    }

    @Test
    void foreignBeneficiaryAndInactiveEvidenceAreRejected() {
        FacilityContext.setFacilityId(facility);
        when(policies.findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary))
                .thenReturn(List.of(policy(facility, UUID.randomUUID(), true)))
                .thenReturn(List.of(policy(facility, beneficiary, false)));
        assertThrows(AccessDeniedException.class, () -> controller.fhirCoverage(beneficiary));
        assertThrows(AccessDeniedException.class, () -> controller.fhirCoverage(beneficiary));
        verify(policies, times(2)).findByFacilityIdAndPatientIdAndActiveTrue(facility, beneficiary);
        verifyNoMoreInteractions(policies);
    }

    private CbhiPolicyEntity policy(UUID facilityId, UUID patientId, boolean active) {
        CbhiPolicyEntity policy = new CbhiPolicyEntity();
        policy.setFacilityId(facilityId);
        policy.setPatientId(patientId);
        policy.setSchemeName("Synthetic test scheme");
        policy.setPolicyNumber("SYN-" + UUID.randomUUID());
        policy.setValidFrom(LocalDate.of(2020, 1, 1));
        policy.setValidUntil(LocalDate.of(2099, 12, 31));
        policy.setActive(active);
        return policy;
    }
}
