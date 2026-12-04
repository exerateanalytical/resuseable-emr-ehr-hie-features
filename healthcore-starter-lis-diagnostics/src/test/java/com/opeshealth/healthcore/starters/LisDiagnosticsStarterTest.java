package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.pharmacylis.service.PharmacyLisService;
import com.opeshealth.healthcore.pharmacylis.service.PharmacyLisService.DiagnosticReportRepository;
import com.opeshealth.healthcore.pharmacylis.service.PharmacyLisService.LabSpecimenRepository;
import com.opeshealth.healthcore.starters.LisDiagnosticsStarter.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class LisDiagnosticsStarterTest {

    @Test
    void rejectsRunViolatingWestgard13sRuleAndAcceptsInControlRun() {
        LisWestgardAndCriticalResultService service = new LisWestgardAndCriticalResultService(
                mock(PharmacyLisService.class),
                mock(LabSpecimenRepository.class),
                mock(DiagnosticReportRepository.class));

        WestgardMultiRuleEvaluation fail = service.evaluateWestgardControlRun(new WestgardControlRunRequest(
                "COBAS-6000", "2823-3", new BigDecimal("4.5"), new BigDecimal("0.2"),
                List.of(new BigDecimal("4.6"), new BigDecimal("5.3"))));
        assertFalse(fail.runAccepted());

        WestgardMultiRuleEvaluation pass = service.evaluateWestgardControlRun(new WestgardControlRunRequest(
                "COBAS-6000", "2823-3", new BigDecimal("4.5"), new BigDecimal("0.2"),
                List.of(new BigDecimal("4.55"), new BigDecimal("4.48"))));
        assertTrue(pass.runAccepted());
    }

    @Test
    void criticalAcknowledgementUsesVerifiedReportAndAuthenticatedLabScientist() {
        var repo = mock(DiagnosticReportRepository.class);
        var service = new LisWestgardAndCriticalResultService(
                mock(PharmacyLisService.class), mock(LabSpecimenRepository.class), repo);
        var facility = java.util.UUID.randomUUID();
        var report = new com.opeshealth.healthcore.pharmacylis.domain.PharmacyLisEntities.DiagnosticReportEntity();
        report.setFacilityId(facility);
        report.setAbnormalFlag("HH");
        report.setVerifiedAt(java.time.Instant.now());
        report.setWestgardQcPassed(true);
        org.mockito.Mockito.when(repo.findByIdAndFacilityId(report.getId(), facility))
                .thenReturn(java.util.Optional.of(report));
        org.mockito.Mockito.when(repo.save(report)).thenReturn(report);
        var req = new CriticalPanicReadBackRequest(report.getId(), "clinician-1", "scientist-1");
        var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
        com.opeshealth.healthcore.security.tenant.FacilityContext.setFacilityId(facility);
        context.setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(
                "scientist-1", null, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("PERM_lab:verify"))));
        try {
            assertThrows(org.springframework.security.access.AccessDeniedException.class,
                    () -> service.recordCriticalPanicReadBack(new CriticalPanicReadBackRequest(report.getId(), "clinician-1", "forged-scientist")));
            org.mockito.Mockito.verifyNoInteractions(repo);
            report.setAbnormalFlag("N");
            assertThrows(IllegalStateException.class, () -> service.recordCriticalPanicReadBack(req));
            org.mockito.Mockito.verify(repo, org.mockito.Mockito.never()).save(report);
            report.setAbnormalFlag("HH");
            assertEquals("clinician-1", service.recordCriticalPanicReadBack(req).getPanicAcknowledgedBy());
            assertEquals("clinician-1", service.recordCriticalPanicReadBack(req).getPanicAcknowledgedBy());
            org.mockito.Mockito.verify(repo, org.mockito.Mockito.times(1)).save(report);
            assertThrows(IllegalStateException.class,
                    () -> service.recordCriticalPanicReadBack(new CriticalPanicReadBackRequest(report.getId(), "clinician-2", "scientist-1")));
            var foreignFacility = java.util.UUID.randomUUID();
            com.opeshealth.healthcore.security.tenant.FacilityContext.setFacilityId(foreignFacility);
            assertThrows(java.util.NoSuchElementException.class, () -> service.recordCriticalPanicReadBack(req));
            org.mockito.Mockito.verify(repo, org.mockito.Mockito.times(1)).save(report);
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            com.opeshealth.healthcore.security.tenant.FacilityContext.clear();
        }
    }

}
