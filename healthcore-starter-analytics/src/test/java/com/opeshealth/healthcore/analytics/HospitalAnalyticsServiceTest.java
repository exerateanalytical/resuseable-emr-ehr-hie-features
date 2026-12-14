/*
 * =============================================================================
 * Opes HealthCore SDK — Hospital Analytics & Quality Measures Unit Tests
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.analytics;

import com.opeshealth.healthcore.analytics.domain.AnalyticsEntities.ClinicalQualityMeasureEntity;
import com.opeshealth.healthcore.analytics.domain.AnalyticsEntities.CohortExportRequestEntity;
import com.opeshealth.healthcore.analytics.service.HospitalAnalyticsService;
import com.opeshealth.healthcore.analytics.service.HospitalAnalyticsService.*;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.http.HttpStatus;
import java.util.List;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class HospitalAnalyticsServiceTest {

    private QualityMeasureRepository cqmRepo;
    private CohortExportRepository cohortRepo;
    private JdbcTemplate jdbc;
    private ClinicalAuditService auditService;
    private HospitalAnalyticsService service;
    private UUID facilityId;

    @BeforeEach
    void setUp() {
        cqmRepo = mock(QualityMeasureRepository.class);
        cohortRepo = mock(CohortExportRepository.class);
        jdbc = mock(JdbcTemplate.class);
        auditService = mock(ClinicalAuditService.class);
        service = new HospitalAnalyticsService(cqmRepo, cohortRepo, jdbc, auditService);
        facilityId = UUID.randomUUID();
        FacilityContext.setFacilityId(facilityId);
        authenticate("qa-analyst-1");
    }

    private void authenticate(String actor) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void calculatesComplianceRateAndRejectsInvalidNumerator() {
        when(cqmRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ClinicalQualityMeasureEntity measure = service.recordQualityMeasure(new RecordQualityMeasureRequest(
                "CMS165v12", "Controlling High Blood Pressure", "2026-Q4",
                78, 104, 4, "hc_emr_observations:BP_SYSTOLIC_DIASTOLIC", "qa-analyst-1"));
        assertEquals(78.0, measure.getComplianceRatePct());

        assertThrows(IllegalArgumentException.class, () ->
                service.recordQualityMeasure(new RecordQualityMeasureRequest(
                        "CMS165v12", "Invalid Measure", "2026-Q4", 105, 100, 0, "src", "qa-analyst-1")));
        assertThrows(IllegalArgumentException.class, () ->
                service.recordQualityMeasure(new RecordQualityMeasureRequest(
                        "TEST", "Invalid Exclusions", "2026-Q4", 0, 1, 2, "synthetic", "qa-analyst-1")));
        assertThrows(IllegalArgumentException.class, () ->
                service.recordQualityMeasure(new RecordQualityMeasureRequest(
                        "TEST", "Invalid Zero Denominator", "2026-Q4", 1, 2, 2, "synthetic", "qa-analyst-1")));
        assertEquals("qa-analyst-1", measure.getCalculatedBy());
        verify(cqmRepo, times(1)).save(any());
        verify(auditService).recordEvent(facilityId.toString(), "qa-analyst-1", null,
                "ANALYTICS_CQM_RECORDED", "HospitalAnalytics", "CMS165v12", null,
                "PENDING_COMMIT", "period=2026-Q4 ratePct=78.0", "internal");
    }

    @Test
    void enforcesSmallCellSuppressionAndFourEyesApprovalOnCohortExports() {
        authenticate("researcher-1");
        when(cohortRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // Fewer than 5 patients must be suppressed for de-identified exports
        assertThrows(ResponseStatusException.class, () ->
                service.requestCohortExport(new RequestCohortExportCommand(
                        "Rare Disease Cohort", "{\"icd10\":\"E70.0\"}", "RESEARCH", true, 5, 3, "researcher-1")));

        CohortExportRequestEntity req = service.requestCohortExport(new RequestCohortExportCommand(
                "Hypertension Cohort", "{\"icd10\":\"I10\"}", "QUALITY_IMPROVEMENT", true, 5, 42, "researcher-1"));
        assertEquals("PENDING_APPROVAL", req.getApprovalStatus());
        assertEquals(64, req.getLineageSha256().length());

        when(cohortRepo.findByIdAndFacilityId(req.getId(), facilityId)).thenReturn(Optional.of(req));

        // Self-approval denied
        assertThrows(AccessDeniedException.class, () -> service.approveCohortExport(req.getId(), "researcher-1"));

        // The requester cannot impersonate the second approver.
        assertThrows(AccessDeniedException.class, () -> service.approveCohortExport(req.getId(), "privacy-officer-1"));
        // Second-party governance officer approval succeeds
        authenticate("privacy-officer-1");
        CohortExportRequestEntity approved = service.approveCohortExport(req.getId(), "privacy-officer-1");
        assertEquals("APPROVED", approved.getApprovalStatus());
        assertEquals("privacy-officer-1", approved.getApprovedBy());
        assertNotNull(approved.getApprovedAt());
        verify(auditService).recordEvent(facilityId.toString(), "privacy-officer-1", null,
                "COHORT_EXPORT_APPROVED", "HospitalAnalytics", req.getId().toString(), null,
                "PENDING_COMMIT", "lineageSha256=" + req.getLineageSha256(), "internal");
        authenticate("privacy-officer-2");
        ResponseStatusException repeated = assertThrows(ResponseStatusException.class,
                () -> service.approveCohortExport(req.getId(), "privacy-officer-2"));
        assertEquals(HttpStatus.CONFLICT, repeated.getStatusCode());
        assertEquals("privacy-officer-1", approved.getApprovedBy());
        verify(cohortRepo, times(2)).save(any());
    }

    @Test
    void deniesUnauthenticatedAndSpoofedMutationActors() {
        RequestCohortExportCommand command = new RequestCohortExportCommand(
                "Synthetic", "{}", "RESEARCH", true, 5, 20, "researcher-1");
        assertThrows(AccessDeniedException.class, () -> service.requestCohortExport(command));
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class, () -> service.requestCohortExport(command));
        assertThrows(AccessDeniedException.class, () ->
                service.approveCohortExport(UUID.randomUUID(), "privacy-officer-1"));
        assertThrows(AccessDeniedException.class, () -> service.recordQualityMeasure(
                new RecordQualityMeasureRequest("TEST", "Synthetic", "2026-Q4", 1, 2, 0, "synthetic", "qa-analyst-1")));
        verifyNoInteractions(cqmRepo, cohortRepo, auditService);
    }

    @Test
    void rejectsForeignMismatchedAndPartiallyApprovedRequests() {
        authenticate("privacy-officer-1");
        CohortExportRequestEntity entity = new CohortExportRequestEntity();
        entity.setFacilityId(UUID.randomUUID());
        entity.setRequestedBy("researcher-1");
        when(cohortRepo.findByIdAndFacilityId(entity.getId(), facilityId)).thenReturn(Optional.of(entity));
        assertThrows(AccessDeniedException.class, () ->
                service.approveCohortExport(entity.getId(), "privacy-officer-1"));
        entity.setFacilityId(facilityId);
        UUID wrongId = UUID.randomUUID();
        when(cohortRepo.findByIdAndFacilityId(wrongId, facilityId)).thenReturn(Optional.of(entity));
        assertThrows(AccessDeniedException.class, () -> service.approveCohortExport(wrongId, "privacy-officer-1"));
        entity.setApprovedBy("prior-approver");
        ResponseStatusException conflict = assertThrows(ResponseStatusException.class, () ->
                service.approveCohortExport(entity.getId(), "privacy-officer-1"));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        assertEquals("prior-approver", entity.getApprovedBy());
        assertEquals("PENDING_APPROVAL", entity.getApprovalStatus());
        verify(cohortRepo, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void rejectsNegativeCohortCountRatherThanNormalizingToZero() {
        authenticate("researcher-1");
        assertThrows(IllegalArgumentException.class, () -> service.requestCohortExport(
                new RequestCohortExportCommand("Synthetic", "{}", "RESEARCH", true, 5, -1, "researcher-1")));
        verifyNoInteractions(cohortRepo, auditService);
    }
}
