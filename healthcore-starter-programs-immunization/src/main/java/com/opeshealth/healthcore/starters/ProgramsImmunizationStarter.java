/*
 * =============================================================================
 * Opes HealthCore SDK — WHO EPI Immunization & HIV/TB Care Cascades Starter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.publichealth.autoconfigure.PublicHealthAutoConfiguration;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ChronicCascadeEntity;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ImmunizationRecordEntity;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ChronicCascadeRepository;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ImmunizationRepository;
import com.opeshealth.healthcore.security.audit.ClinicalAudit;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Facility-scoped review of recorded immunization and HIV treatment data.
 * Not a validated national immunization schedule or official UNAIDS indicator.
 */
@AutoConfiguration(after = PublicHealthAutoConfiguration.class)
public class ProgramsImmunizationStarter {

    public record EpiPatientScheduleStatus(
            UUID patientId,
            int totalDosesRecorded,
            List<String> completedVaccineDoses,
            List<String> overdueCatchUpVaccines,
            boolean defaulterFollowUpRequired
    ) {}

    public record UnaidsCascadeMetrics(
            String programName,
            int enrolledPatients,
            int activeOnArtOrTreatment,
            int viralLoadSuppressedBelow1000,
            int undetectableBelow50,
            int requiringEnhancedAdherenceCounseling,
            Double viralSuppressionRatePercent
    ) {}

    @Bean
    @ConditionalOnMissingBean
    public WhoEpiAndChronicCascadeService whoEpiAndChronicCascadeService(
            PublicHealthService publicHealthService,
            ImmunizationRepository immunizationRepository,
            ChronicCascadeRepository chronicCascadeRepository, ObjectProvider<ProgramReadAuthority> authorities) {
        return new WhoEpiAndChronicCascadeService(
                publicHealthService, immunizationRepository, chronicCascadeRepository, authorities.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public WhoEpiAndChronicCascadeController whoEpiAndChronicCascadeController(
            WhoEpiAndChronicCascadeService epiCascadeService) {
        return new WhoEpiAndChronicCascadeController(epiCascadeService);
    }

    /** Trusted host must independently verify patient access and reporting scope.
     * No default authority is provided. */
    public interface ProgramReadAuthority {
        boolean mayReadPatient(Authentication actor, UUID facility, UUID patient);
        boolean mayReadHivSnapshot(Authentication actor, UUID facility);
    }

    public static class WhoEpiAndChronicCascadeService {

        private final PublicHealthService publicHealthService;
        private final ImmunizationRepository immunizationRepository;
        private final ChronicCascadeRepository chronicCascadeRepository;
        private final ProgramReadAuthority authority;

        public WhoEpiAndChronicCascadeService(
                PublicHealthService publicHealthService,
                ImmunizationRepository immunizationRepository,
                ChronicCascadeRepository chronicCascadeRepository) {
            this(publicHealthService, immunizationRepository, chronicCascadeRepository, null);
        }

        public WhoEpiAndChronicCascadeService(
                PublicHealthService publicHealthService,
                ImmunizationRepository immunizationRepository,
                ChronicCascadeRepository chronicCascadeRepository,
                ProgramReadAuthority authority) {
            this.authority = authority;
            this.publicHealthService = Objects.requireNonNull(publicHealthService, "PublicHealthService is required");
            this.immunizationRepository = Objects.requireNonNull(immunizationRepository, "ImmunizationRepository is required");
            this.chronicCascadeRepository = Objects.requireNonNull(chronicCascadeRepository, "ChronicCascadeRepository is required");
        }

        private UUID requireFacility() {
            return FacilityContext.getFacilityId()
                    .orElseThrow(() -> new AccessDeniedException("Active facility required"));
        }

        private Authentication requireActor(String... permissions) {
            Authentication actor = SecurityContextHolder.getContext().getAuthentication();
            if (authority == null || actor == null || !actor.isAuthenticated()
                    || actor instanceof AnonymousAuthenticationToken
                    || actor.getAuthorities().stream().noneMatch(a ->
                            Arrays.asList(permissions).contains(a.getAuthority()))) {
                throw new AccessDeniedException("Authorized program reader required");
            }
            return actor;
        }

        /** Review recorded due dates only; does not calculate vaccine eligibility or a catch-up regimen. */
        @Transactional(readOnly = true)
        public EpiPatientScheduleStatus evaluatePatientEpiSchedule(UUID patientId) {
            if (patientId == null) throw new IllegalArgumentException("patientId is required");
            UUID facility = requireFacility();
            Authentication actor = requireActor("PERM_immunization:write", "PERM_patient:read");
            if (!authority.mayReadPatient(actor, facility, patientId)) {
                throw new AccessDeniedException("Patient unavailable");
            }
            List<ImmunizationRecordEntity> records =
                    immunizationRepository.findByFacilityIdAndPatientId(facility, patientId);
            LocalDate today = LocalDate.now(ZoneId.of("Africa/Douala"));
            Map<String, Set<Integer>> doses = new TreeMap<>();
            Map<String, ImmunizationRecordEntity> latest = new TreeMap<>();
            for (ImmunizationRecordEntity r : records) {
                if (!facility.equals(r.getFacilityId()) || !patientId.equals(r.getPatientId())) {
                    throw new AccessDeniedException("Unexpected immunization scope");
                }
                String code = r.getCvxCode();
                if (code == null || code.isBlank() || r.getDoseNumber() < 1
                        || r.getDoseNumber() == Integer.MAX_VALUE) {
                    throw new IllegalStateException("Incomplete recorded dose evidence");
                }
                if (!doses.computeIfAbsent(code, k -> new TreeSet<>()).add(r.getDoseNumber())) {
                    throw new IllegalStateException("Ambiguous duplicate dose evidence");
                }
                latest.merge(code, r, (a, b) -> a.getDoseNumber() > b.getDoseNumber() ? a : b);
            }
            List<String> completed = new ArrayList<>();
            List<String> overdue = new ArrayList<>();
            doses.forEach((code, numbers) -> numbers.forEach(n -> completed.add(code + " (Dose " + n + ")")));
            latest.forEach((code, r) -> {
                if (r.getNextDueDate() != null && ChronoUnit.DAYS.between(r.getNextDueDate(), today) > 14) {
                    overdue.add(code + " Dose " + (r.getDoseNumber() + 1)
                            + " (due " + r.getNextDueDate() + ")");
                }
            });
            return new EpiPatientScheduleStatus(patientId, completed.size(), List.copyOf(completed),
                    List.copyOf(overdue), !overdue.isEmpty());
        }

        /** Provisional recorded HIV snapshot; not an official UNAIDS indicator.
         * Missing viral loads are not suppressed. An absent denominator yields null.
         * The historical counseling field counts recorded loads >=1000, not a treatment recommendation.
         */
        @Transactional(readOnly = true)
        @ClinicalAudit(action = "PROGRAM_UNAIDS_CASCADE_METRICS", resourceType = "ChronicCascade")
        public UnaidsCascadeMetrics calculateUnaidsCascadeMetrics(String programName) {
            UUID facility = requireFacility();
            Authentication actor = requireActor("PERM_program:manage", "PERM_surveillance:report");
            if (!authority.mayReadHivSnapshot(actor, facility)) {
                throw new AccessDeniedException("HIV reporting scope unavailable");
            }
            if (programName == null || !"HIV_ART".equals(programName.trim().toUpperCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Only the recorded HIV_ART snapshot is supported");
            }
            String targetProgram = "HIV_ART";
            List<ChronicCascadeEntity> rows =
                    chronicCascadeRepository.findByFacilityIdAndProgramCode(facility, targetProgram);
            Set<UUID> subjects = new HashSet<>();
            int active = 0, suppressed = 0, undetectable = 0, requiringEac = 0;
            for (ChronicCascadeEntity row : rows) {
                if (!facility.equals(row.getFacilityId()) || !targetProgram.equals(row.getProgramCode())) {
                    throw new AccessDeniedException("Unexpected program scope");
                }
                if (row.getPatientId() == null || !subjects.add(row.getPatientId())) {
                    throw new IllegalStateException("Missing or ambiguous patient evidence");
                }
                Integer vl = row.getViralLoadCopiesMl();
                if (vl != null && vl < 0) throw new IllegalStateException("Invalid recorded viral load");
                if (!Set.of("ACTIVE", "SUPPRESSED").contains(Objects.toString(row.getOutcomeStatus(), ""))) continue;
                if (row.getRegimen() == null || row.getRegimen().isBlank()) {
                    throw new IllegalStateException("Missing recorded treatment evidence");
                }
                active++;
                if (vl == null) continue;
                if (vl < 1000) {
                    suppressed++;
                    if (vl < 50) undetectable++;
                } else {
                    requiringEac++;
                }
            }
            Double suppressionPct = active == 0 ? null : Math.round((suppressed * 10000.0) / active) / 100.0;
            return new UnaidsCascadeMetrics(targetProgram, subjects.size(), active, suppressed,
                    undetectable, requiringEac, suppressionPct);
        }
    }

    @RestController
    @RequestMapping("/api/v1/programs-immunization")
    @Tag(name = "WHO EPI Immunization & HIV/TB Care Cascades", description = "Provisional facility-scoped recorded evidence review; not an official schedule or indicator")
    public static class WhoEpiAndChronicCascadeController {

        private final WhoEpiAndChronicCascadeService epiCascadeService;

        public WhoEpiAndChronicCascadeController(WhoEpiAndChronicCascadeService epiCascadeService) {
            this.epiCascadeService = epiCascadeService;
        }

        @GetMapping("/epi-schedule/{patientId}")
        @PreAuthorize("hasAuthority('PERM_immunization:write') or hasAuthority('PERM_patient:read')")
        @Operation(summary = "Review recorded vaccine doses and overdue recorded due dates")
        public EpiPatientScheduleStatus evaluateEpiSchedule(@PathVariable UUID patientId) {
            return epiCascadeService.evaluatePatientEpiSchedule(patientId);
        }

        @GetMapping("/unaids-95-95-95-metrics")
        @PreAuthorize("hasAuthority('PERM_program:manage') or hasAuthority('PERM_surveillance:report')")
        @Operation(summary = "Review provisional recorded HIV treatment and viral load counts")
        public UnaidsCascadeMetrics getUnaidsMetrics(@RequestParam(defaultValue = "HIV_ART") String programName) {
            return epiCascadeService.calculateUnaidsCascadeMetrics(programName);
        }
    }
}
