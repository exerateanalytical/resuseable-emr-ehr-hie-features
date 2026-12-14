/*
 * =============================================================================
 * Opes HealthCore SDK — CHW GPS Households, iCCM/MUAC & Home Care Starter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.publichealth.autoconfigure.PublicHealthAutoConfiguration;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ChwHouseholdEntity;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ChwVisitEntity;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.HomeCarePlanEntity;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ChwHouseholdRepository;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ChwVisitRepository;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.HomeCarePlanRepository;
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

import java.util.*;

/**
 * CHW visit persistence adapter. A trusted host authority must validate membership,
 * observation provenance and approved clinical policy before use; none is supplied here.
 */
@AutoConfiguration(after = PublicHealthAutoConfiguration.class)
public class ChwHomeCareStarter {

    public record IccmPediatricTriageInput(
            UUID householdId,
            UUID patientId,
            int ageInMonths,
            int respiratoryRatePerMin,
            Integer muacMm,
            boolean malariaRdtPositive,
            boolean diarrheaPresent,
            boolean generalDangerSignsPresent
    ) {}

    public record IccmTriageOutcome(
            UUID visitId,
            String nutritionalStatus,
            boolean fastBreathingPneumoniaSuspected,
            boolean urgentHospitalReferralRequired,
            String referralQrToken,
            List<String> recommendedCommunityTreatments
    ) {}

    @Bean
    @ConditionalOnMissingBean
    public ChwIccmAndHomeCareTriageService chwIccmAndHomeCareTriageService(
            PublicHealthService publicHealthService,
            ChwHouseholdRepository householdRepository,
            ChwVisitRepository visitRepository,
            HomeCarePlanRepository homeCarePlanRepository, ObjectProvider<ChwAssessmentAuthority> authorities) {
        return new ChwIccmAndHomeCareTriageService(
                publicHealthService, householdRepository, visitRepository, homeCarePlanRepository, authorities.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public ChwIccmAndHomeCareController chwIccmAndHomeCareController(
            ChwIccmAndHomeCareTriageService triageService) {
        return new ChwIccmAndHomeCareController(triageService);
    }

    /** Trusted host integration: independently verify actor, household/patient membership,
     * observation completeness and provenance, and a currently approved clinical policy.
     * Never implement from caller assertions alone. No default implementation is installed.
     */
    public interface ChwAssessmentAuthority {
        ApprovedAssessment authorizeAndAssess(Authentication actor, UUID facilityId, IccmPediatricTriageInput input);
    }

    public record ApprovedAssessment(UUID facilityId, UUID householdId, UUID patientId,
            String verifiedChwId, String nutritionalStatus, boolean fastBreathing,
            boolean urgentReferral, List<String> approvedRecommendations) {}

    public static class ChwIccmAndHomeCareTriageService {

        private final PublicHealthService publicHealthService;
        private final ChwHouseholdRepository householdRepository;
        private final ChwVisitRepository visitRepository;
        private final HomeCarePlanRepository homeCarePlanRepository;
        private final ChwAssessmentAuthority authority;

        public ChwIccmAndHomeCareTriageService(
                PublicHealthService publicHealthService,
                ChwHouseholdRepository householdRepository,
                ChwVisitRepository visitRepository,
                HomeCarePlanRepository homeCarePlanRepository) {
            this(publicHealthService, householdRepository, visitRepository, homeCarePlanRepository, null);
        }

        public ChwIccmAndHomeCareTriageService(
                PublicHealthService publicHealthService,
                ChwHouseholdRepository householdRepository,
                ChwVisitRepository visitRepository,
                HomeCarePlanRepository homeCarePlanRepository,
                ChwAssessmentAuthority authority) {
            this.authority = authority;
            this.publicHealthService = Objects.requireNonNull(publicHealthService, "PublicHealthService is required");
            this.householdRepository = Objects.requireNonNull(householdRepository, "ChwHouseholdRepository is required");
            this.visitRepository = Objects.requireNonNull(visitRepository, "ChwVisitRepository is required");
            this.homeCarePlanRepository = Objects.requireNonNull(homeCarePlanRepository, "HomeCarePlanRepository is required");
        }

        /**
         * Persists a scoped visit only after independently authorized clinical assessment.
         * This adapter does not supply clinical rules or prescribe medication.
         */
        @Transactional
        @ClinicalAudit(action = "CHW_ICCM_PEDIATRIC_TRIAGE", resourceType = "ChwVisit")
        public IccmTriageOutcome evaluateIccmPediatricVisit(IccmPediatricTriageInput input) {
            Objects.requireNonNull(input, "IccmPediatricTriageInput must not be null");
            UUID facility = FacilityContext.getFacilityId()
                    .orElseThrow(() -> new AccessDeniedException("Active facility required"));
            Authentication actor = SecurityContextHolder.getContext().getAuthentication();
            if (actor == null || !actor.isAuthenticated() || actor instanceof AnonymousAuthenticationToken
                    || actor.getAuthorities().stream().noneMatch(a -> "PERM_chw:visit:write".equals(a.getAuthority()))
                    || authority == null) {
                throw new AccessDeniedException("Authenticated CHW assessment authority required");
            }
            if (input.householdId() == null || input.patientId() == null || input.ageInMonths() < 0
                    || input.ageInMonths() >= 60 || input.respiratoryRatePerMin() <= 0
                    || (input.muacMm() != null && input.muacMm() <= 0)) {
                throw new IllegalArgumentException("Explicit and valid pediatric observation required");
            }
            ChwHouseholdEntity household = householdRepository.findByIdAndFacilityId(input.householdId(), facility)
                    .orElseThrow(() -> new AccessDeniedException("Household unavailable"));
            if (!facility.equals(household.getFacilityId()) || !input.householdId().equals(household.getId())) {
                throw new AccessDeniedException("Household unavailable");
            }
            ApprovedAssessment approved = authority.authorizeAndAssess(actor, facility, input);
            if (approved == null || !facility.equals(approved.facilityId())
                    || !input.householdId().equals(approved.householdId())
                    || !input.patientId().equals(approved.patientId())
                    || approved.verifiedChwId() == null || approved.verifiedChwId().isBlank()
                    || approved.verifiedChwId().length() > 120
                    || !approved.verifiedChwId().equals(household.getAssignedChwId())
                    || approved.nutritionalStatus() == null || approved.nutritionalStatus().isBlank()
                    || approved.approvedRecommendations() == null
                    || (input.generalDangerSignsPresent() && !approved.urgentReferral())) {
                throw new AccessDeniedException("Approved assessment scope or safety evidence invalid");
            }
            List<String> recommendations = List.copyOf(approved.approvedRecommendations());
            ChwVisitEntity visit = new ChwVisitEntity();
            visit.setHouseholdId(input.householdId());
            visit.setPatientId(input.patientId());
            visit.setChwId(approved.verifiedChwId());
            visit.setProgramType("ICCM_UNDER5");
            visit.setMuacMm(input.muacMm());
            visit.setDangerSignsPresent(input.generalDangerSignsPresent());
            if (approved.urgentReferral()) {
                visit.setReferralQrToken("OPES-REF-" + UUID.randomUUID());
            }
            ChwVisitEntity saved = visitRepository.save(visit);
            return new IccmTriageOutcome(saved.getId(), approved.nutritionalStatus(),
                    approved.fastBreathing(), approved.urgentReferral(),
                    saved.getReferralQrToken(), recommendations);
        }
    }

    @RestController
    @RequestMapping("/api/v1/chw-homecare")
    @Tag(name = "CHW Field Visits, iCCM/MUAC & Home Care", description = "Independently authorized pediatric assessment and referral reference persistence")
    public static class ChwIccmAndHomeCareController {

        private final ChwIccmAndHomeCareTriageService triageService;

        public ChwIccmAndHomeCareController(ChwIccmAndHomeCareTriageService triageService) {
            this.triageService = triageService;
        }

        @PostMapping("/iccm-triage")
        @PreAuthorize("hasAuthority('PERM_chw:visit:write')")
        @Operation(summary = "Persist an independently authorized under-5 field visit")
        public IccmTriageOutcome evaluateIccmVisit(@RequestBody IccmPediatricTriageInput input) {
            return triageService.evaluateIccmPediatricVisit(input);
        }
    }
}
