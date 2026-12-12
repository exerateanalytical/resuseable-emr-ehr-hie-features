/*
 * =============================================================================
 * Opes HealthCore SDK — CRVS Birth, WHO MCCD Death & Mortuary Starter Module
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.autoconfigure.HospitalOpsAutoConfiguration;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.CrvsBirthDeathEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.CrvsRepository;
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

import java.util.*;

/**
 * CRVS and mortuary draft validation. Registration and custody release are unavailable
 * until authenticated evidence, patient membership, and durable approval workflows exist.
 */
@AutoConfiguration(after = HospitalOpsAutoConfiguration.class)
public class CrvsMortuaryStarter {

    /**
     * Existing local draft screening list; not a comprehensive or clinically approved
     * WHO mortality coding rule set.
     */
    private static final Set<String> WHO_MCCD_ILL_DEFINED_SOLE_CODES = Set.of(
            "R99", "I46.9", "R09.2", "R57.9", "R54", "R68.8"
    );

    public record WhoMccdDeathRegistrationRequest(
            UUID facilityId,
            UUID patientId,
            String immediateCauseLine1aIcd10,
            String antecedentCauseLine1bIcd10,
            String underlyingCauseLine1cIcd10,
            String certifyingPractitionerId,
            String mortuaryBayTag
    ) {}

    public record MortuaryChainOfCustodyReleaseRequest(
            UUID crvsRecordId,
            String attendingPhysicianId,
            String mortuaryOfficerId,
            String nextOfKinFullName,
            String nextOfKinNationalId
    ) {}

    public record MortuaryReleaseReceipt(
            UUID crvsRecordId,
            String certificateNumber,
            String mortuaryBayTag,
            String releasedToNextOfKin,
            String releaseStatus
    ) {}

    @Bean
    @ConditionalOnMissingBean
    public CrvsAndMortuaryChainOfCustodyService crvsAndMortuaryChainOfCustodyService(
            HospitalOpsService hospitalOpsService,
            CrvsRepository crvsRepository) {
        return new CrvsAndMortuaryChainOfCustodyService(hospitalOpsService, crvsRepository);
    }

    @Bean
    @ConditionalOnMissingBean
    public CrvsMortuaryComplianceController crvsMortuaryComplianceController(
            CrvsAndMortuaryChainOfCustodyService crvsMortuaryService) {
        return new CrvsMortuaryComplianceController(crvsMortuaryService);
    }

    public static class CrvsAndMortuaryChainOfCustodyService {

        private final HospitalOpsService hospitalOpsService;
        private final CrvsRepository crvsRepository;

        public CrvsAndMortuaryChainOfCustodyService(
                HospitalOpsService hospitalOpsService,
                CrvsRepository crvsRepository) {
            this.hospitalOpsService = Objects.requireNonNull(hospitalOpsService, "HospitalOpsService is required");
            this.crvsRepository = Objects.requireNonNull(crvsRepository, "CrvsRepository is required");
        }

        /**
         * Non-persistent input screening only. Retains all submitted cause lines and
         * claimed practitioner/compartment; none is authenticated or certified here.
         */
        public WhoMccdDeathRegistrationRequest screenDeathDraft(WhoMccdDeathRegistrationRequest req) {
            Objects.requireNonNull(req, "Death registration request required");
            UUID facility = FacilityContext.getFacilityId()
                    .orElseThrow(() -> new AccessDeniedException("Active facility required"));
            if (!facility.equals(req.facilityId())) {
                throw new AccessDeniedException("Explicit matching facility required");
            }
            if (req.patientId() == null) {
                throw new IllegalArgumentException("Patient identifier required");
            }
            String line1a = screenCode(req.immediateCauseLine1aIcd10());
            String line1b = screenCode(req.antecedentCauseLine1bIcd10());
            String line1c = screenCode(req.underlyingCauseLine1cIcd10());
            if (line1a == null || (line1c != null && line1b == null)) {
                throw new IllegalArgumentException("Immediate cause required; cause lines must not contain gaps");
            }
            String candidate = line1c != null ? line1c : (line1b != null ? line1b : line1a);
            if (WHO_MCCD_ILL_DEFINED_SOLE_CODES.contains(candidate)) {
                throw new IllegalArgumentException("Submitted cause requires mortality coding review");
            }
            if (req.certifyingPractitionerId() == null || req.certifyingPractitionerId().isBlank()
                    || req.certifyingPractitionerId().length() > 120) {
                throw new IllegalArgumentException("Claimed practitioner identifier required");
            }
            if (req.mortuaryBayTag() != null && (req.mortuaryBayTag().isBlank() || req.mortuaryBayTag().length() > 48)) {
                throw new IllegalArgumentException("Invalid submitted compartment");
            }
            return new WhoMccdDeathRegistrationRequest(facility, req.patientId(), line1a, line1b, line1c,
                    req.certifyingPractitionerId(), req.mortuaryBayTag());
        }

        private static String screenCode(String raw) {
            if (raw == null || raw.isBlank()) return null;
            String code = raw.trim().toUpperCase(Locale.ROOT);
            if (!code.matches("[A-Z][0-9]{2}(\\.[A-Z0-9]{1,4})?")) {
                throw new IllegalArgumentException("Invalid submitted code syntax");
            }
            return code;
        }

        @Transactional
        @ClinicalAudit(action = "CRVS_WHO_MCCD_REGISTER", resourceType = "CrvsBirthDeath")
        public CrvsBirthDeathEntity validateAndRegisterWhoMccdDeath(WhoMccdDeathRegistrationRequest req) {
            screenDeathDraft(req);
            // The current entity cannot retain the full causal sequence or authenticated
            // certifier, and requires a certificate number. Do not invent one or drop evidence.
            throw new AccessDeniedException("Registration unavailable pending verified evidence workflow");
        }

        @Transactional
        @ClinicalAudit(action = "MORTUARY_CUSTODY_RELEASE", resourceType = "CrvsBirthDeath")
        public MortuaryReleaseReceipt verifyAndReleaseMortuaryCustody(MortuaryChainOfCustodyReleaseRequest req) {
            Objects.requireNonNull(req, "Custody request required");
            // Distinct caller-supplied strings are not independent authenticated approvals.
            // Never read or mutate custody records or concatenate national ID into compartment.
            throw new AccessDeniedException("Custody release unavailable pending authenticated approvals");
        }

    }

    @RestController
    @RequestMapping("/api/v1/crvs-mortuary")
    @Tag(name = "CRVS Birth, WHO MCCD Death & Mortuary", description = "WHO ICD-10 Medical Certificate of Cause of Death validation and mortuary chain-of-custody release")
    public static class CrvsMortuaryComplianceController {

        private final CrvsAndMortuaryChainOfCustodyService crvsMortuaryService;

        public CrvsMortuaryComplianceController(CrvsAndMortuaryChainOfCustodyService crvsMortuaryService) {
            this.crvsMortuaryService = crvsMortuaryService;
        }

        @PostMapping("/mccd-validate-and-register")
        @PreAuthorize("hasAuthority('PERM_crvs:certify')")
        @Operation(summary = "Registration unavailable pending verified evidence workflow")
        public CrvsBirthDeathEntity registerMccdDeath(@RequestBody WhoMccdDeathRegistrationRequest request) {
            return crvsMortuaryService.validateAndRegisterWhoMccdDeath(request);
        }

        @PostMapping("/chain-of-custody/release")
        @PreAuthorize("hasAuthority('PERM_crvs:certify') or hasAuthority('PERM_facility:manage')")
        @Operation(summary = "Custody release unavailable pending authenticated approvals")
        public MortuaryReleaseReceipt releaseMortuaryCustody(@RequestBody MortuaryChainOfCustodyReleaseRequest request) {
            return crvsMortuaryService.verifyAndReleaseMortuaryCustody(request);
        }
    }
}
