/*
 * =============================================================================
 * Opes HealthCore SDK — Radiology RIS Unit Tests
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.radiology;

import com.opeshealth.healthcore.radiology.domain.RadiologyRisEntities.ModalityWorklistEntity;
import com.opeshealth.healthcore.radiology.domain.RadiologyRisEntities.RadiologyReportEntity;
import com.opeshealth.healthcore.radiology.service.RadiologyRisService;
import com.opeshealth.healthcore.radiology.service.RadiologyRisService.*;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

class RadiologyRisServiceTest {

    private ModalityWorklistRepository worklistRepo;
    private RadiologyReportRepository reportRepo;
    private ClinicalAuditService auditService;
    private RadiologyRisService service;
    private UUID facilityId;

    @BeforeEach
    void setUp() {
        worklistRepo = mock(ModalityWorklistRepository.class);
        reportRepo = mock(RadiologyReportRepository.class);
        auditService = mock(ClinicalAuditService.class);
        service = new RadiologyRisService(worklistRepo, reportRepo, auditService);
        facilityId = UUID.randomUUID();
        FacilityContext.setFacilityId(facilityId);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("synthetic-authenticated-subject", null, List.of()));
    }

    @AfterEach
    void tearDown() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsInvalidDicomUidAndUnsupportedModality() {
        assertThrows(IllegalArgumentException.class, () ->
                service.scheduleImagingExam(new ScheduleExamRequest(
                        UUID.randomUUID(), null, "INVALID", "71046", "Chest X-Ray",
                        "Chest", "Cough", "XR_BAY_1", "dr-1", false, null)));

        assertThrows(IllegalArgumentException.class, () ->
                service.scheduleImagingExam(new ScheduleExamRequest(
                        UUID.randomUUID(), null, "CT", "70450", "Head CT",
                        "Head", "Trauma", "CT_1", "dr-1", true, "bad-uid-001")));
    }

    @Test
    void enforcesMppsCompletionBeforeSigningAndClosedLoopCriticalReadback() {
        when(worklistRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(reportRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ModalityWorklistEntity exam = service.scheduleImagingExam(new ScheduleExamRequest(
                UUID.randomUUID(), null, "CT", "70450", "CT Head Without Contrast",
                "Brain", "Acute headache", "CT_MAIN", "dr-er-1", true, null));
        when(worklistRepo.findByIdAndFacilityId(exam.getId(), facilityId)).thenReturn(Optional.of(exam));

        // Cannot sign before MPPS COMPLETED
        assertThrows(ResponseStatusException.class, () ->
                service.signReport(new SignRadiologyReportRequest(
                        exam.getId(), "Acute hemorrhage", "Intracranial bleed", "dr-rad-1", true, "NEURO_CRITICAL", null)));

        service.updateMpps(exam.getId(), new MppsUpdateRequest("COMPLETED", "tech-01", 3, 210));
        assertEquals("COMPLETED", exam.getMppsStatus());

        RadiologyReportEntity report = service.signReport(new SignRadiologyReportRequest(
                exam.getId(), "Acute subdural hematoma", "Subdural hematoma with midline shift",
                "dr-rad-1", true, "NEURO_CRITICAL", null));
        assertTrue(report.isCriticalFinding());
        assertFalse(report.isCriticalAcknowledged());

        when(reportRepo.findByIdAndFacilityId(report.getId(), facilityId)).thenReturn(Optional.of(report));
        assertThrows(IllegalArgumentException.class, () ->
                service.acknowledgeCriticalFinding(report.getId(), new AcknowledgeCriticalRequest("dr-er-1", "")));

        RadiologyReportEntity acked = service.acknowledgeCriticalFinding(
                report.getId(), new AcknowledgeCriticalRequest("dr-er-1", "Verbal read-back completed; neurosurgery consulted."));
        assertTrue(acked.isCriticalAcknowledged());
        assertEquals("dr-er-1", acked.getAcknowledgedBy());
        assertNotNull(acked.getAcknowledgedAt());
        verify(auditService).recordEvent(facilityId.toString(), "synthetic-authenticated-subject", null,
                "RIS_MWL_SCHEDULED", "RadiologyRis", exam.getAccessionNumber(), exam.getPatientId(),
                "PENDING_COMMIT", "modality=CT stat=true", "internal");
        verify(auditService).recordEvent(facilityId.toString(), "synthetic-authenticated-subject", null,
                "RIS_CRITICAL_FINDING_ACKNOWLEDGED", "RadiologyRis", report.getAccessionNumber(), report.getPatientId(),
                "PENDING_COMMIT", "critical=true", "internal");

        var originalTime = acked.getAcknowledgedAt();
        var originalNotes = acked.getReadbackNotes();
        clearInvocations(reportRepo, auditService);
        ResponseStatusException conflict = assertThrows(ResponseStatusException.class, () ->
                service.acknowledgeCriticalFinding(report.getId(), new AcknowledgeCriticalRequest("other", "replacement")));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        assertEquals("dr-er-1", acked.getAcknowledgedBy());
        assertEquals(originalTime, acked.getAcknowledgedAt());
        assertEquals(originalNotes, acked.getReadbackNotes());
        verify(reportRepo, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void rejectsUnauthenticatedMutationBeforeRepositoryAccess() {
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class, () ->
                service.updateMpps(UUID.randomUUID(), new MppsUpdateRequest("COMPLETED", "tech", 1, 1)));
        verifyNoInteractions(worklistRepo, reportRepo, auditService);
    }

    @Test
    void rejectsForeignWorklistAndReportBeforeMutation() {
        ModalityWorklistEntity exam = new ModalityWorklistEntity();
        exam.setFacilityId(UUID.randomUUID());
        exam.setPatientId(UUID.randomUUID());
        when(worklistRepo.findByIdAndFacilityId(exam.getId(), facilityId)).thenReturn(Optional.of(exam));
        assertThrows(AccessDeniedException.class, () ->
                service.updateMpps(exam.getId(), new MppsUpdateRequest("COMPLETED", "tech", 1, 1)));
        assertEquals("SCHEDULED", exam.getMppsStatus());

        RadiologyReportEntity report = new RadiologyReportEntity();
        report.setFacilityId(UUID.randomUUID());
        report.setPatientId(UUID.randomUUID());
        report.setCriticalFinding(true);
        when(reportRepo.findByIdAndFacilityId(report.getId(), facilityId)).thenReturn(Optional.of(report));
        assertThrows(AccessDeniedException.class, () ->
                service.acknowledgeCriticalFinding(report.getId(), new AcknowledgeCriticalRequest("clinician", "readback")));
        assertFalse(report.isCriticalAcknowledged());
        verify(worklistRepo, never()).save(any());
        verify(reportRepo, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void rejectsAmendmentOfAnotherExamInSameFacility() {
        ModalityWorklistEntity exam = new ModalityWorklistEntity();
        exam.setFacilityId(facilityId);
        exam.setPatientId(UUID.randomUUID());
        exam.setStudyInstanceUid("1.2.3");
        exam.setAccessionNumber("SYNTHETIC-EXAM");
        exam.setMppsStatus("COMPLETED");
        RadiologyReportEntity prior = new RadiologyReportEntity();
        prior.setFacilityId(facilityId);
        prior.setPatientId(exam.getPatientId());
        prior.setWorklistItemId(UUID.randomUUID());
        prior.setStudyInstanceUid(exam.getStudyInstanceUid());
        prior.setAccessionNumber(exam.getAccessionNumber());
        when(worklistRepo.findByIdAndFacilityId(exam.getId(), facilityId)).thenReturn(Optional.of(exam));
        when(reportRepo.findByIdAndFacilityId(prior.getId(), facilityId)).thenReturn(Optional.of(prior));
        ResponseStatusException conflict = assertThrows(ResponseStatusException.class, () ->
                service.signReport(new SignRadiologyReportRequest(exam.getId(), "Synthetic findings",
                        "Synthetic impression", "rad", false, null, prior.getId())));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        verify(reportRepo, never()).save(any());
        verifyNoInteractions(auditService);
    }
}
