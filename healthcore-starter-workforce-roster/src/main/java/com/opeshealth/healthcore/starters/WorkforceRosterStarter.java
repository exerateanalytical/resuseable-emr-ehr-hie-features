/*
 * =============================================================================
 * Opes HealthCore SDK — Workforce Credential Gate & Shift Roster Starter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.autoconfigure.HospitalOpsAutoConfiguration;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.PractitionerCredentialEntity;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.WorkforceRosterEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.CredentialRepository;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.WorkforceRosterRepository;
import com.opeshealth.healthcore.security.audit.ClinicalAudit;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * End-to-end Workforce Medical License Expiry Gate &amp; Safe Clinical Duty-Hour Roster
 * draft module checking recorded credential fields, facility scope and a previous-day
 * night-to-day/morning restriction. Recorded credentials are not independent council
 * verification; full duty-hour, concurrency and escalation workflows remain outstanding.
 */
@AutoConfiguration(after = HospitalOpsAutoConfiguration.class)
public class WorkforceRosterStarter {

    public record VerifiedShiftAssignmentRequest(
            UUID facilityId,
            String practitionerId,
            String department,
            LocalDate shiftDate,
            String shiftType,
            boolean onCallEscalation
    ) {}

    public record CredentialComplianceAudit(
            UUID facilityId,
            int totalPractitioners,
            int activeValidCredentials,
            int expiringWithin30Days,
            int expiredOrSuspendedCredentials,
            List<String> blockedPractitionerIds
    ) {}

    @Bean
    @ConditionalOnMissingBean
    public WorkforceCredentialAndRosterService workforceCredentialAndRosterService(
            HospitalOpsService hospitalOpsService,
            CredentialRepository credentialRepository,
            WorkforceRosterRepository workforceRosterRepository) {
        return new WorkforceCredentialAndRosterService(
                hospitalOpsService, credentialRepository, workforceRosterRepository);
    }

    @Bean
    @ConditionalOnMissingBean
    public WorkforceCredentialAndRosterController workforceCredentialAndRosterController(
            WorkforceCredentialAndRosterService rosterService) {
        return new WorkforceCredentialAndRosterController(rosterService);
    }

    public static class WorkforceCredentialAndRosterService {

        private final HospitalOpsService hospitalOpsService;
        private final CredentialRepository credentialRepository;
        private final WorkforceRosterRepository workforceRosterRepository;

        public WorkforceCredentialAndRosterService(
                HospitalOpsService hospitalOpsService,
                CredentialRepository credentialRepository,
                WorkforceRosterRepository workforceRosterRepository) {
            this.hospitalOpsService = Objects.requireNonNull(hospitalOpsService, "HospitalOpsService is required");
            this.credentialRepository = Objects.requireNonNull(credentialRepository, "CredentialRepository is required");
            this.workforceRosterRepository = Objects.requireNonNull(workforceRosterRepository, "WorkforceRosterRepository is required");
        }

        /**
         * Verifies that the practitioner holds an active, non-expired medical council license
         * on the date of the shift and checks fatigue rules (no NIGHT shift followed immediately
         * by a MORNING shift on the next calendar day) before persisting the roster assignment.
         */
        @Transactional
        @ClinicalAudit(action = "WORKFORCE_ASSIGN_VERIFIED_SHIFT", resourceType = "WorkforceRoster")
        public WorkforceRosterEntity assignVerifiedClinicalShift(VerifiedShiftAssignmentRequest req) {
            Objects.requireNonNull(req, "VerifiedShiftAssignmentRequest must not be null");
            if (req.facilityId() == null || req.practitionerId() == null || req.practitionerId().isBlank()) {
                throw new IllegalArgumentException("facilityId and practitionerId are required for shift assignment");
            }
            UUID facility = requireScope(req.facilityId());
            if (req.shiftDate() == null || req.department() == null || req.department().isBlank()
                    || req.department().trim().length() > 64 || req.practitionerId().trim().length() > 120
                    || req.shiftType() == null) {
                throw new IllegalArgumentException("Explicit valid shift date, department, practitioner and shift type required");
            }
            LocalDate shiftDate = req.shiftDate();
            String normShift = req.shiftType().trim().toUpperCase(Locale.ROOT);
            if (!Set.of("DAY", "MORNING", "NIGHT", "ON_CALL").contains(normShift)) {
                throw new IllegalArgumentException("Unsupported shift type");
            }
            // The existing entity has no independent escalation flag. Never silently discard it.
            if (req.onCallEscalation()) {
                throw new IllegalArgumentException("On-call escalation requires a persistent escalation workflow");
            }

            PractitionerCredentialEntity cred = credentialRepository
                    .findByFacilityIdAndPractitionerId(req.facilityId(), req.practitionerId().trim())
                    .orElseThrow(() -> new SecurityException("Cannot roster practitioner '" + req.practitionerId()
                            + "': no verified medical council credential on file for facility " + req.facilityId()));

            if (!facility.equals(cred.getFacilityId()) || !req.practitionerId().trim().equals(cred.getPractitionerId())) {
                throw new AccessDeniedException("Credential scope mismatch");
            }
            if (cred.isSuspended() || cred.getExpiresOn() == null || cred.getExpiresOn().isBefore(shiftDate)
                    || cred.getLicenseNumber() == null || cred.getLicenseNumber().isBlank()
                    || cred.getRegulatoryCouncil() == null || cred.getRegulatoryCouncil().isBlank()) {
                throw new SecurityException("Clinical License Gate blocked shift assignment for '"
                        + req.practitionerId() + "': license expired on " + cred.getExpiresOn()
                        + " or suspended=" + cred.isSuspended());
            }

            // Safe Duty-Hour Fatigue Check: block MORNING shift if practitioner worked NIGHT shift the previous day
            if ("MORNING".equals(normShift) || "DAY".equals(normShift)) {
                List<WorkforceRosterEntity> prevDayShifts = workforceRosterRepository
                        .findByFacilityIdAndShiftDate(req.facilityId(), shiftDate.minusDays(1));
                if (prevDayShifts.stream().anyMatch(s -> !facility.equals(s.getFacilityId()))) {
                    throw new AccessDeniedException("Roster scope mismatch");
                }
                boolean workedPrevNight = prevDayShifts.stream().anyMatch(s ->
                        req.practitionerId().trim().equalsIgnoreCase(s.getPractitionerId())
                                && "NIGHT".equalsIgnoreCase(s.getShiftType()));
                if (workedPrevNight) {
                    throw new IllegalStateException("Clinical Fatigue Safety Gate: practitioner '"
                            + req.practitionerId() + "' worked NIGHT shift on " + shiftDate.minusDays(1)
                            + " and cannot be assigned an immediate MORNING turnaround shift on " + shiftDate);
                }
            }

            WorkforceRosterEntity roster = new WorkforceRosterEntity();
            roster.setFacilityId(req.facilityId());
            roster.setPractitionerId(req.practitionerId().trim());
            roster.setDepartmentCode(req.department().trim());
            roster.setShiftDate(shiftDate);
            roster.setShiftType(normShift);

            return workforceRosterRepository.save(roster);
        }

        /**
         * Audits medical council license validity across all facility staff in PostgreSQL.
         */
        @Transactional(readOnly = true)
        public CredentialComplianceAudit auditFacilityCredentials(UUID facilityId) {
            UUID facility = requireScope(facilityId);
            List<PractitionerCredentialEntity> all = credentialRepository.findByFacilityId(facility);
            if (all.stream().anyMatch(c -> !facility.equals(c.getFacilityId()))) {
                throw new AccessDeniedException("Credential audit scope mismatch");
            }

            LocalDate today = LocalDate.now();
            LocalDate thirtyDaysOut = today.plus(30, ChronoUnit.DAYS);
            int valid = 0;
            int expiringSoon = 0;
            int expiredOrSuspended = 0;
            List<String> blocked = new ArrayList<>();

            for (PractitionerCredentialEntity c : all) {
                if (c.isSuspended() || c.getExpiresOn() == null || c.getExpiresOn().isBefore(today)
                        || c.getLicenseNumber() == null || c.getLicenseNumber().isBlank()
                        || c.getRegulatoryCouncil() == null || c.getRegulatoryCouncil().isBlank()) {
                    expiredOrSuspended++;
                    blocked.add(c.getPractitionerId());
                } else {
                    valid++;
                    if (!c.getExpiresOn().isAfter(thirtyDaysOut)) {
                        expiringSoon++;
                    }
                }
            }

            return new CredentialComplianceAudit(
                    facilityId,
                    all.size(),
                    valid,
                    expiringSoon,
                    expiredOrSuspended,
                    List.copyOf(blocked)
            );
        }

        private static UUID requireScope(UUID requestedFacility) {
            UUID active = FacilityContext.getFacilityId()
                    .orElseThrow(() -> new AccessDeniedException("Active facility required"));
            if (!active.equals(requestedFacility)) {
                throw new AccessDeniedException("Explicit matching facility required");
            }
            return active;
        }
    }

    @RestController
    @RequestMapping("/api/v1/workforce-roster")
    @Tag(name = "Workforce Credential Gate & Shift Roster", description = "Medical council license expiry enforcement and safe clinical duty-hour fatigue protection")
    public static class WorkforceCredentialAndRosterController {

        private final WorkforceCredentialAndRosterService rosterService;

        public WorkforceCredentialAndRosterController(WorkforceCredentialAndRosterService rosterService) {
            this.rosterService = rosterService;
        }

        @PostMapping("/assign-verified-shift")
        @PreAuthorize("hasAuthority('PERM_facility:manage') or hasAuthority('PERM_staff:onboard')")
        @Operation(summary = "Assign a clinical shift after verifying active medical license and duty-hour rest rules")
        public WorkforceRosterEntity assignVerifiedShift(@RequestBody VerifiedShiftAssignmentRequest request) {
            return rosterService.assignVerifiedClinicalShift(request);
        }

        @GetMapping("/credential-audit")
        @PreAuthorize("hasAuthority('PERM_facility:manage') or hasAuthority('PERM_staff:onboard')")
        @Operation(summary = "Audit medical council license validity and upcoming 30-day expirations")
        public CredentialComplianceAudit auditCredentials(@RequestParam UUID facilityId) {
            return rosterService.auditFacilityCredentials(facilityId);
        }
    }
}
