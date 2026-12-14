/*
 * =============================================================================
 * Opes HealthCore SDK — HIPAA Safe-Harbor De-Identification & Research Starter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.autoconfigure.HospitalOpsAutoConfiguration;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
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
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import java.util.*;

/**
 * Restricted research pseudonymization starter. No default cohort authority is installed.
 * This component is not a determination of anonymization, Safe Harbor or legal compliance.
 */
@AutoConfiguration(after = HospitalOpsAutoConfiguration.class)
public class DeidentificationResearchStarter {

    public record ClinicalResearchSourceRow(
            UUID patientId,
            int birthYear,
            String gender,
            String postalCode,
            String diagnosisIcd10,
            String clinicalNoteFreeText
    ) {}

    public record SafeHarborCohortExportRequest(
            String studyProtocolId,
            String researchSalt,
            int minimumKAnonymity,
            List<ClinicalResearchSourceRow> records
    ) {}

    public record DeidentifiedResearchRecord(
            String researchSubjectHash,
            String ageBracketOrYear,
            String gender,
            String region3DigitPrefix,
            String diagnosisIcd10,
            String scrubbedClinicalSummary
    ) {}

    public record SafeHarborCohortExportResult(
            String studyProtocolId,
            Instant exportedAt,
            int inputRecordCount,
            int exportedRecordCount,
            int suppressedForKAnonymityCount,
            int achievedMinEquivalenceClassSize,
            boolean kAnonymitySatisfied,
            List<DeidentifiedResearchRecord> cohort
    ) {}

    @Bean
    @ConditionalOnMissingBean
    public HipaaSafeHarborDeidentificationService hipaaSafeHarborDeidentificationService(
            HospitalOpsService hospitalOpsService, ObjectProvider<ResearchCohortAuthority> authorities) {
        return new HipaaSafeHarborDeidentificationService(hospitalOpsService, authorities.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public HipaaSafeHarborDeidentificationController hipaaSafeHarborDeidentificationController(
            HipaaSafeHarborDeidentificationService deidentificationService) {
        return new HipaaSafeHarborDeidentificationController(deidentificationService);
    }

    /**
     * Trusted host integration only. Must independently validate the authenticated actor,
     * facility membership, active study approval, lawful purpose and approved cohort provenance.
     * Never register an adapter backed by request-supplied rows or keys.
     * No implementation is provided by this starter.
     */
    public interface ResearchCohortAuthority {
        AuthorizedCohort authorizeAndLoad(Authentication actor, UUID facilityId, String studyProtocolId);
    }

    public record AuthorizedCohort(UUID facilityId, String studyProtocolId,
                                   List<ClinicalResearchSourceRow> rows, SecretKey studyKey) {
        @Override public String toString() { return "AuthorizedCohort[redacted]"; }
    }

    public static class HipaaSafeHarborDeidentificationService {

        private static final int MINIMUM_K = 5;
        private final ResearchCohortAuthority authority;

        public HipaaSafeHarborDeidentificationService(HospitalOpsService hospitalOpsService) {
            this(hospitalOpsService, null);
        }

        public HipaaSafeHarborDeidentificationService(HospitalOpsService hospitalOpsService,
                                                       ResearchCohortAuthority authority) {
            Objects.requireNonNull(hospitalOpsService, "HospitalOpsService is required");
            this.authority = authority;
        }

        /**
         * Pseudonymizes an independently approved cohort, with conservative field suppression.
         * Row-level pseudonyms remain sensitive; k-anonymity alone does not prove anonymity.
         */
        @ClinicalAudit(action = "RESEARCH_SAFE_HARBOR_COHORT_EXPORT", resourceType = "DeidentifiedCohort")
        public SafeHarborCohortExportResult exportSafeHarborCohort(SafeHarborCohortExportRequest request) {
            if (request == null || authority == null) {
                throw new AccessDeniedException("Approved research cohort authority required");
            }
            UUID facility = FacilityContext.getFacilityId()
                    .orElseThrow(() -> new AccessDeniedException("Active facility required"));
            Authentication actor = SecurityContextHolder.getContext().getAuthentication();
            if (actor == null || !actor.isAuthenticated() || actor instanceof AnonymousAuthenticationToken
                    || actor.getAuthorities().stream().noneMatch(a -> "PERM_research:export".equals(a.getAuthority()))) {
                throw new AccessDeniedException("Authenticated research export permission required");
            }
            String study = request.studyProtocolId();
            if (study == null || !study.matches("[A-Za-z0-9._-]{1,128}")
                    || request.researchSalt() != null || (request.records() != null && !request.records().isEmpty())
                    || request.minimumKAnonymity() < MINIMUM_K) {
                throw new AccessDeniedException("Explicit study, minimum k of five and server-owned cohort required");
            }
            AuthorizedCohort approved = authority.authorizeAndLoad(actor, facility, study);
            if (approved == null || !facility.equals(approved.facilityId())
                    || !study.equals(approved.studyProtocolId()) || approved.rows() == null
                    || approved.studyKey() == null || !"HmacSHA256".equalsIgnoreCase(approved.studyKey().getAlgorithm())
                    || approved.studyKey().getEncoded() == null || approved.studyKey().getEncoded().length < 32) {
                throw new AccessDeniedException("Approved cohort scope or study key invalid");
            }
            int year = LocalDate.now(ZoneId.of("Africa/Douala")).getYear();
            Set<UUID> subjects = new HashSet<>();
            List<DeidentifiedResearchRecord> transformed = new ArrayList<>();
            Map<List<String>, Integer> counts = new HashMap<>();
            for (ClinicalResearchSourceRow row : approved.rows()) {
                if (row == null || row.patientId() == null || !subjects.add(row.patientId())
                        || row.birthYear() > year || row.birthYear() < year - 130) {
                    throw new AccessDeniedException("Cohort contains duplicate or invalid subject evidence");
                }
                int age = year - row.birthYear();
                String ageBand = age >= 89 ? "90+" : (age / 10 * 10) + "-" + (age / 10 * 10 + 9);
                String gender = switch (row.gender() == null ? "" : row.gender().trim().toUpperCase(Locale.ROOT)) {
                    case "F", "FEMALE" -> "female";
                    case "M", "MALE" -> "male";
                    default -> "unknown";
                };
                // Postal code, diagnosis and free text are not released by this component.
                DeidentifiedResearchRecord record = new DeidentifiedResearchRecord(
                        pseudonym(approved.studyKey(), facility, study, row.patientId()), ageBand,
                        gender, "SUPPRESSED", "", "");
                transformed.add(record);
                counts.merge(List.of(ageBand, gender), 1, Integer::sum);
            }
            List<DeidentifiedResearchRecord> released = new ArrayList<>();
            int minClass = Integer.MAX_VALUE;
            for (DeidentifiedResearchRecord record : transformed) {
                int size = counts.get(List.of(record.ageBracketOrYear(), record.gender()));
                if (size >= request.minimumKAnonymity()) {
                    released.add(record);
                    minClass = Math.min(minClass, size);
                }
            }
            return new SafeHarborCohortExportResult(study, Instant.now(), transformed.size(), released.size(),
                    transformed.size() - released.size(), released.isEmpty() ? 0 : minClass,
                    !released.isEmpty(), List.copyOf(released));
        }

        private static String pseudonym(SecretKey key, UUID facility, String study, UUID patient) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(key);
                return HexFormat.of().formatHex(mac.doFinal(
                        ("healthcore-research-v1|" + facility + "|" + study + "|" + patient)
                                .getBytes(StandardCharsets.UTF_8)));
            } catch (GeneralSecurityException e) {
                throw new AccessDeniedException("Research pseudonymization unavailable");
            }
        }
    }

    @RestController
    @RequestMapping("/api/v1/deidentification")
    @Tag(name = "Restricted Research Export", description = "Approved cohort pseudonymization and suppression; not a legal compliance determination")
    public static class HipaaSafeHarborDeidentificationController {

        private final HipaaSafeHarborDeidentificationService deidentificationService;

        public HipaaSafeHarborDeidentificationController(HipaaSafeHarborDeidentificationService deidentificationService) {
            this.deidentificationService = deidentificationService;
        }

        @PostMapping("/safe-harbor-cohort")
        @PreAuthorize("hasAuthority('PERM_research:export')")
        @Operation(summary = "Pseudonymize an independently approved cohort with minimum class suppression")
        public SafeHarborCohortExportResult exportCohort(@RequestBody SafeHarborCohortExportRequest request) {
            return deidentificationService.exportSafeHarborCohort(request);
        }
    }
}
