/*
 * =============================================================================
 * Opes HealthCore SDK — Radiology RIS Service & REST API
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.radiology.service;

import com.opeshealth.healthcore.radiology.domain.RadiologyRisEntities.ModalityWorklistEntity;
import com.opeshealth.healthcore.radiology.domain.RadiologyRisEntities.RadiologyReportEntity;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

public class RadiologyRisService {

    private static final Pattern DICOM_UID_PATTERN = Pattern.compile("^(0|[1-9][0-9]*)(\\.(0|[1-9][0-9]*))*$");
    private static final Set<String> ALLOWED_MODALITIES = Set.of("CT", "MR", "DX", "CR", "XR", "US", "MG", "RF", "NM", "PT");
    private static final String OPES_DICOM_OID_ROOT = "1.2.826.0.1.3680043.10.942";

    public interface ModalityWorklistRepository extends JpaRepository<ModalityWorklistEntity, UUID> {
        Optional<ModalityWorklistEntity> findByIdAndFacilityId(UUID id, UUID facilityId);
        List<ModalityWorklistEntity> findByFacilityIdOrderByStatUrgentDescScheduledAtAsc(UUID facilityId);
        List<ModalityWorklistEntity> findByFacilityIdAndMppsStatusOrderByStatUrgentDescScheduledAtAsc(UUID facilityId, String mppsStatus);
        List<ModalityWorklistEntity> findByFacilityIdAndPatientIdOrderByScheduledAtDesc(UUID facilityId, UUID patientId);
    }

    public interface RadiologyReportRepository extends JpaRepository<RadiologyReportEntity, UUID> {
        Optional<RadiologyReportEntity> findByIdAndFacilityId(UUID id, UUID facilityId);
        List<RadiologyReportEntity> findByFacilityIdAndCriticalFindingTrueAndCriticalAcknowledgedFalseOrderBySignedAtAsc(UUID facilityId);
        List<RadiologyReportEntity> findByFacilityIdAndPatientIdOrderBySignedAtDesc(UUID facilityId, UUID patientId);
    }

    public record ScheduleExamRequest(
            UUID patientId,
            UUID encounterId,
            String modality,
            String procedureCode,
            String procedureDescription,
            String bodySite,
            String clinicalIndication,
            String scheduledStationAe,
            String orderingClinicianId,
            boolean statUrgent,
            String customStudyInstanceUid
    ) {}

    public record MppsUpdateRequest(
            String status,
            String performingTechnologistId,
            int seriesCount,
            int instanceCount
    ) {}

    public record SignRadiologyReportRequest(
            UUID worklistItemId,
            String findingsText,
            String impressionText,
            String radiologistId,
            boolean criticalFinding,
            String criticalCategory,
            UUID supersedesReportId
    ) {}

    public record AcknowledgeCriticalRequest(
            String acknowledgedBy,
            String readbackNotes
    ) {}

    private final ModalityWorklistRepository worklistRepo;
    private final RadiologyReportRepository reportRepo;
    private final ClinicalAuditService auditService;

    public RadiologyRisService(
            ModalityWorklistRepository worklistRepo,
            RadiologyReportRepository reportRepo,
            ClinicalAuditService auditService) {
        this.worklistRepo = worklistRepo;
        this.reportRepo = reportRepo;
        this.auditService = auditService;
    }

    private UUID requireFacilityId() {
        return FacilityContext.getFacilityId()
                .orElseThrow(() -> new AccessDeniedException("Missing authenticated facility context for Radiology RIS."));
    }

    private String requireAuditActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken
                || auth.getName() == null || auth.getName().isBlank() || auth.getName().length() > 120) {
            throw new AccessDeniedException("Authenticated audit actor required for Radiology RIS mutation.");
        }
        return auth.getName();
    }

    private ModalityWorklistEntity requireWorklist(UUID id, UUID facilityId) {
        if (id == null) throw new IllegalArgumentException("Worklist item identifier is required.");
        ModalityWorklistEntity item = worklistRepo.findByIdAndFacilityId(id, facilityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Worklist item not found"));
        if (!id.equals(item.getId()) || !facilityId.equals(item.getFacilityId()) || item.getPatientId() == null) {
            throw new AccessDeniedException("Unexpected worklist ownership or identity.");
        }
        return item;
    }

    private RadiologyReportEntity requireReport(UUID id, UUID facilityId) {
        if (id == null) throw new IllegalArgumentException("Report identifier is required.");
        RadiologyReportEntity report = reportRepo.findByIdAndFacilityId(id, facilityId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Radiology report not found"));
        if (!id.equals(report.getId()) || !facilityId.equals(report.getFacilityId()) || report.getPatientId() == null) {
            throw new AccessDeniedException("Unexpected report ownership or identity.");
        }
        return report;
    }

    @Transactional
    public ModalityWorklistEntity scheduleImagingExam(ScheduleExamRequest req) {
        UUID facilityId = requireFacilityId();
        String auditActor = requireAuditActor();
        if (req == null || req.patientId() == null) {
            throw new IllegalArgumentException("patientId is required to schedule an imaging exam.");
        }
        String modality = req.modality() == null ? "" : req.modality().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_MODALITIES.contains(modality)) {
            throw new IllegalArgumentException("Unsupported DICOM modality: " + req.modality());
        }
        if (req.procedureCode() == null || req.procedureCode().isBlank()
                || req.procedureDescription() == null || req.procedureDescription().isBlank()
                || req.orderingClinicianId() == null || req.orderingClinicianId().isBlank()) {
            throw new IllegalArgumentException("procedureCode, procedureDescription, and orderingClinicianId are required.");
        }

        String studyUid = (req.customStudyInstanceUid() != null && !req.customStudyInstanceUid().isBlank())
                ? req.customStudyInstanceUid().trim()
                : generateDicomStudyUid();
        if (studyUid.length() > 64 || !DICOM_UID_PATTERN.matcher(studyUid).matches()) {
            throw new IllegalArgumentException("Invalid DICOM StudyInstanceUID: " + studyUid);
        }

        ModalityWorklistEntity item = new ModalityWorklistEntity();
        item.setFacilityId(facilityId);
        item.setPatientId(req.patientId());
        item.setEncounterId(req.encounterId());
        item.setAccessionNumber("ACC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT));
        item.setStudyInstanceUid(studyUid);
        item.setModality(modality);
        item.setProcedureCode(req.procedureCode().trim());
        item.setProcedureDescription(req.procedureDescription().trim());
        item.setBodySite(req.bodySite());
        item.setClinicalIndication(req.clinicalIndication());
        item.setScheduledStationAe(req.scheduledStationAe());
        item.setOrderingClinicianId(req.orderingClinicianId().trim());
        item.setStatUrgent(req.statUrgent());
        item.setMppsStatus("SCHEDULED");

        ModalityWorklistEntity saved = worklistRepo.save(item);
        audit(facilityId, req.patientId(), auditActor, "RIS_MWL_SCHEDULED",
                saved.getAccessionNumber(), "modality=" + modality + " stat=" + req.statUrgent());
        return saved;
    }

    @Transactional
    public ModalityWorklistEntity updateMpps(UUID worklistId, MppsUpdateRequest req) {
        UUID facilityId = requireFacilityId();
        String auditActor = requireAuditActor();
        if (req == null) throw new IllegalArgumentException("MPPS update is required.");
        ModalityWorklistEntity item = requireWorklist(worklistId, facilityId);

        String next = req.status() == null ? "" : req.status().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("IN_PROGRESS", "COMPLETED", "DISCONTINUED").contains(next)) {
            throw new IllegalArgumentException("Invalid MPPS transition status: " + req.status());
        }
        if ("COMPLETED".equals(item.getMppsStatus()) || "DISCONTINUED".equals(item.getMppsStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Cannot modify terminal MPPS state: " + item.getMppsStatus());
        }
        if ("IN_PROGRESS".equals(next) && item.getStartedAt() == null) {
            item.setStartedAt(Instant.now());
        }
        if ("COMPLETED".equals(next) || "DISCONTINUED".equals(next)) {
            item.setCompletedAt(Instant.now());
        }
        item.setMppsStatus(next);
        if (req.performingTechnologistId() != null && !req.performingTechnologistId().isBlank()) {
            item.setPerformingTechnologistId(req.performingTechnologistId().trim());
        }
        item.setSeriesCount(Math.max(0, req.seriesCount()));
        item.setInstanceCount(Math.max(0, req.instanceCount()));

        ModalityWorklistEntity saved = worklistRepo.save(item);
        audit(facilityId, saved.getPatientId(), auditActor, "RIS_MPPS_" + next,
                saved.getAccessionNumber(), "series=" + saved.getSeriesCount() + " instances=" + saved.getInstanceCount());
        return saved;
    }

    @Transactional
    public RadiologyReportEntity signReport(SignRadiologyReportRequest req) {
        UUID facilityId = requireFacilityId();
        String auditActor = requireAuditActor();
        if (req == null) throw new IllegalArgumentException("Report request is required.");
        ModalityWorklistEntity item = requireWorklist(req.worklistItemId(), facilityId);
        if (!"COMPLETED".equals(item.getMppsStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Radiology report can only be signed after MPPS status is COMPLETED (current=" + item.getMppsStatus() + ").");
        }
        if (req.findingsText() == null || req.findingsText().isBlank()
                || req.impressionText() == null || req.impressionText().isBlank()
                || req.radiologistId() == null || req.radiologistId().isBlank()) {
            throw new IllegalArgumentException("findingsText, impressionText, and radiologistId are required.");
        }
        if (req.criticalFinding() && (req.criticalCategory() == null || req.criticalCategory().isBlank())) {
            throw new IllegalArgumentException("criticalCategory is required when criticalFinding=true.");
        }

        String status = "FINAL";
        if (req.supersedesReportId() != null) {
            RadiologyReportEntity prior = requireReport(req.supersedesReportId(), facilityId);
            if (!item.getId().equals(prior.getWorklistItemId())
                    || !item.getPatientId().equals(prior.getPatientId())
                    || !Objects.equals(item.getStudyInstanceUid(), prior.getStudyInstanceUid())
                    || !Objects.equals(item.getAccessionNumber(), prior.getAccessionNumber())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Prior report does not belong to this imaging exam.");
            }
            status = "AMENDED";
        }

        RadiologyReportEntity report = new RadiologyReportEntity();
        report.setFacilityId(facilityId);
        report.setWorklistItemId(item.getId());
        report.setPatientId(item.getPatientId());
        report.setAccessionNumber(item.getAccessionNumber());
        report.setStudyInstanceUid(item.getStudyInstanceUid());
        report.setReportStatus(status);
        report.setFindingsText(req.findingsText().trim());
        report.setImpressionText(req.impressionText().trim());
        report.setRadiologistId(req.radiologistId().trim());
        report.setCriticalFinding(req.criticalFinding());
        report.setCriticalCategory(req.criticalCategory());
        report.setCriticalAcknowledged(!req.criticalFinding());
        report.setSupersedesReportId(req.supersedesReportId());

        RadiologyReportEntity saved = reportRepo.save(report);
        audit(facilityId, saved.getPatientId(), auditActor, "RIS_REPORT_SIGNED_" + status,
                saved.getAccessionNumber(), "critical=" + saved.isCriticalFinding());
        return saved;
    }

    @Transactional
    public RadiologyReportEntity acknowledgeCriticalFinding(UUID reportId, AcknowledgeCriticalRequest req) {
        UUID facilityId = requireFacilityId();
        String auditActor = requireAuditActor();
        if (req == null || req.acknowledgedBy() == null || req.acknowledgedBy().isBlank()
                || req.readbackNotes() == null || req.readbackNotes().isBlank()) {
            throw new IllegalArgumentException("acknowledgedBy and readbackNotes are mandatory for closed-loop critical finding acknowledgment.");
        }
        RadiologyReportEntity report = requireReport(reportId, facilityId);
        if (!report.isCriticalFinding()) {
            throw new IllegalArgumentException("Report does not have an active critical finding.");
        }
        if (report.isCriticalAcknowledged() || report.getAcknowledgedAt() != null
                || report.getAcknowledgedBy() != null || report.getReadbackNotes() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Critical finding acknowledgment already exists.");
        }
        report.setCriticalAcknowledged(true);
        report.setAcknowledgedBy(req.acknowledgedBy().trim());
        report.setReadbackNotes(req.readbackNotes().trim());
        report.setAcknowledgedAt(Instant.now());

        RadiologyReportEntity saved = reportRepo.save(report);
        audit(facilityId, saved.getPatientId(), auditActor, "RIS_CRITICAL_FINDING_ACKNOWLEDGED",
                saved.getAccessionNumber(), "critical=true");
        return saved;
    }

    @Transactional(readOnly = true)
    public List<ModalityWorklistEntity> listWorklist(String mppsStatus) {
        UUID facilityId = requireFacilityId();
        if (mppsStatus != null && !mppsStatus.isBlank()) {
            return worklistRepo.findByFacilityIdAndMppsStatusOrderByStatUrgentDescScheduledAtAsc(
                    facilityId, mppsStatus.trim().toUpperCase(Locale.ROOT));
        }
        return worklistRepo.findByFacilityIdOrderByStatUrgentDescScheduledAtAsc(facilityId);
    }

    @Transactional(readOnly = true)
    public List<RadiologyReportEntity> listUnacknowledgedCriticalFindings() {
        UUID facilityId = requireFacilityId();
        return reportRepo.findByFacilityIdAndCriticalFindingTrueAndCriticalAcknowledgedFalseOrderBySignedAtAsc(facilityId);
    }

    public static String generateDicomStudyUid() {
        long epochMillis = Instant.now().toEpochMilli();
        long suffix = Math.abs(UUID.randomUUID().getLeastSignificantBits() % 1_000_000_000L);
        return OPES_DICOM_OID_ROOT + "." + epochMillis + "." + suffix;
    }

    private void audit(UUID facilityId, UUID patientId, String actor, String action, String resourceId, String detail) {
        if (auditService != null) {
            // The audit transaction is independent of the enclosing clinical mutation.
            // Do not claim the clinical transaction has committed.
            auditService.recordEvent(facilityId.toString(), actor, null, action, "RadiologyRis",
                    resourceId, patientId, "PENDING_COMMIT", detail, "internal");
        }
    }

    @RestController
    @RequestMapping("/api/v1/ris")
    @Tag(name = "Radiology RIS & Critical Findings", description = "Durable DICOM MWL, MPPS, structured reporting, and closed-loop critical finding notification")
    public static class RadiologyRisController {
        private final RadiologyRisService service;

        public RadiologyRisController(RadiologyRisService service) {
            this.service = service;
        }

        @PostMapping("/worklist")
        @PreAuthorize("hasAuthority('PERM_order:sign')")
        @Operation(summary = "Schedule imaging exam on DICOM Modality Worklist")
        public ModalityWorklistEntity schedule(@RequestBody ScheduleExamRequest request) {
            return service.scheduleImagingExam(request);
        }

        @GetMapping("/worklist")
        @PreAuthorize("hasAuthority('PERM_patient:read')")
        @Operation(summary = "Query tenant-scoped Modality Worklist prioritized by STAT urgency")
        public List<ModalityWorklistEntity> listWorklist(@RequestParam(required = false) String status) {
            return service.listWorklist(status);
        }

        @PatchMapping("/worklist/{id}/mpps")
        @PreAuthorize("hasAuthority('PERM_dicom:index') or hasAuthority('PERM_imaging:report:sign')")
        @Operation(summary = "Update Modality Performed Procedure Step (MPPS) state")
        public ModalityWorklistEntity updateMpps(@PathVariable UUID id, @RequestBody MppsUpdateRequest request) {
            return service.updateMpps(id, request);
        }

        @PostMapping("/reports")
        @PreAuthorize("hasAuthority('PERM_imaging:report:sign')")
        @Operation(summary = "Sign structured radiology report or immutable addendum")
        public RadiologyReportEntity signReport(@RequestBody SignRadiologyReportRequest request) {
            return service.signReport(request);
        }

        @PostMapping("/reports/{reportId}/acknowledge-critical")
        @PreAuthorize("hasAuthority('PERM_encounter:sign') or hasAuthority('PERM_order:sign')")
        @Operation(summary = "Record closed-loop clinician verbal read-back acknowledgment for critical imaging finding")
        public RadiologyReportEntity acknowledgeCritical(
                @PathVariable UUID reportId,
                @RequestBody AcknowledgeCriticalRequest request) {
            return service.acknowledgeCriticalFinding(reportId, request);
        }

        @GetMapping("/reports/critical-unacknowledged")
        @PreAuthorize("hasAuthority('PERM_patient:read')")
        @Operation(summary = "List unacknowledged critical imaging findings for active facility")
        public List<RadiologyReportEntity> unacknowledgedCritical() {
            return service.listUnacknowledgedCriticalFindings();
        }
    }
}
