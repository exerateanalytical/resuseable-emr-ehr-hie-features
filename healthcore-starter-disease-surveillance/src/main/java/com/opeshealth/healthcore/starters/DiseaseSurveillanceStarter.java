/*
 * =============================================================================
 * Opes HealthCore SDK — IDSR Disease Surveillance & Epidemic Intelligence Starter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.publichealth.autoconfigure.PublicHealthAutoConfiguration;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ContactTracingLinkEntity;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.SurveillanceCaseEntity;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ContactTracingRepository;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.SurveillanceCaseRepository;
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
 * Facility-scoped review of recorded surveillance rows and contact links.
 * Not an official district bulletin, validated outbreak alert or epidemiological attack rate.
 */
@AutoConfiguration(after = PublicHealthAutoConfiguration.class)
public class DiseaseSurveillanceStarter {

    public record DistrictEpidemicBulletin(
            String districtCode,
            int totalNotifiableCases,
            Integer labConfirmedCases,
            Map<String, Integer> casesByIcd10,
            List<String> activeOutbreakAlerts,
            int recordedConfirmedClassifications,
            String evidenceStatus
    ) {}

    public record ContactTracingNetworkSummary(
            UUID indexCaseId,
            int totalContactsTraced,
            Integer highRiskContacts,
            Integer symptomaticContactsConverted,
            Double secondaryAttackRatePercent,
            List<UUID> contactLinkIds,
            int recordedSymptomaticConversionStatuses,
            String evidenceStatus
    ) {}

    @Bean
    @ConditionalOnMissingBean
    public IdsrEpidemicIntelligenceService idsrEpidemicIntelligenceService(
            PublicHealthService publicHealthService,
            SurveillanceCaseRepository surveillanceCaseRepository,
            ContactTracingRepository contactTracingRepository, ObjectProvider<SurveillanceReadAuthority> authorities) {
        return new IdsrEpidemicIntelligenceService(
                publicHealthService, surveillanceCaseRepository, contactTracingRepository, authorities.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public IdsrEpidemicIntelligenceController idsrEpidemicIntelligenceController(
            IdsrEpidemicIntelligenceService intelligenceService) {
        return new IdsrEpidemicIntelligenceController(intelligenceService);
    }

    /** Host must verify actor membership and authorized reporting/individual case access. */
    public interface SurveillanceReadAuthority {
        boolean mayReadDistrictSnapshot(Authentication actor, UUID facility, String district);
        boolean mayReadContactRing(Authentication actor, UUID facility, UUID indexCase);
    }

    public static class IdsrEpidemicIntelligenceService {

        private final PublicHealthService publicHealthService;
        private final SurveillanceCaseRepository surveillanceCaseRepository;
        private final ContactTracingRepository contactTracingRepository;
        private final SurveillanceReadAuthority authority;

        public IdsrEpidemicIntelligenceService(
                PublicHealthService publicHealthService,
                SurveillanceCaseRepository surveillanceCaseRepository,
                ContactTracingRepository contactTracingRepository) {
            this(publicHealthService, surveillanceCaseRepository, contactTracingRepository, null);
        }

        public IdsrEpidemicIntelligenceService(PublicHealthService publicHealthService,
                SurveillanceCaseRepository surveillanceCaseRepository,
                ContactTracingRepository contactTracingRepository, SurveillanceReadAuthority authority) {
            this.authority = authority;
            this.publicHealthService = Objects.requireNonNull(publicHealthService, "PublicHealthService is required");
            this.surveillanceCaseRepository = Objects.requireNonNull(surveillanceCaseRepository, "SurveillanceCaseRepository is required");
            this.contactTracingRepository = Objects.requireNonNull(contactTracingRepository, "ContactTracingRepository is required");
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
                throw new AccessDeniedException("Authorized surveillance reader required");
            }
            return actor;
        }

        /** Recorded rows only, with no validated lab provenance, reporting period or outbreak policy. */
        @Transactional(readOnly = true)
        @ClinicalAudit(action = "IDSR_GENERATE_DISTRICT_BULLETIN", resourceType = "SurveillanceCase")
        public DistrictEpidemicBulletin generateDistrictBulletin(String districtCode) {
            if (districtCode == null || districtCode.isBlank()) {
                throw new IllegalArgumentException("districtCode is required");
            }
            UUID facility = requireFacility();
            Authentication actor = requireActor("PERM_surveillance:report", "PERM_dhis2:export");
            String district = districtCode.trim();
            if (!authority.mayReadDistrictSnapshot(actor, facility, district)) {
                throw new AccessDeniedException("District snapshot unavailable");
            }
            List<SurveillanceCaseEntity> cases =
                    surveillanceCaseRepository.findByFacilityIdAndDistrictCode(facility, district);
            Set<UUID> ids = new HashSet<>();
            int recordedConfirmed = 0;
            Map<String, Integer> byIcd10 = new TreeMap<>();
            for (SurveillanceCaseEntity c : cases) {
                if (!facility.equals(c.getFacilityId()) || !district.equals(c.getDistrictCode())) {
                    throw new AccessDeniedException("Unexpected surveillance scope");
                }
                if (c.getId() == null || !ids.add(c.getId()) || c.getDiseaseIcd10() == null
                        || c.getDiseaseIcd10().isBlank() || c.getCaseClassification() == null
                        || c.getCaseClassification().isBlank()) {
                    throw new IllegalStateException("Incomplete or duplicate recorded case evidence");
                }
                if ("CONFIRMED".equalsIgnoreCase(c.getCaseClassification())) recordedConfirmed++;
                byIcd10.merge(c.getDiseaseIcd10(), 1, Integer::sum);
            }
            // A stored classification (including a legacy default) is not verified laboratory evidence.
            return new DistrictEpidemicBulletin(district, ids.size(), null,
                    Collections.unmodifiableMap(byIcd10), null, recordedConfirmed,
                    "RECORDED_ROWS_ONLY_LAB_AND_ALERTS_UNVERIFIED");
        }

        /** Link counts only; exposure type is not risk and link counts are not a susceptible cohort. */
        @Transactional(readOnly = true)
        public ContactTracingNetworkSummary analyzeContactTracingRing(UUID indexCaseId) {
            if (indexCaseId == null) throw new IllegalArgumentException("indexCaseId is required");
            UUID facility = requireFacility();
            Authentication actor = requireActor("PERM_surveillance:report");
            if (!authority.mayReadContactRing(actor, facility, indexCaseId)) {
                throw new AccessDeniedException("Index case unavailable");
            }
            SurveillanceCaseEntity parent = surveillanceCaseRepository
                    .findByIdAndFacilityId(indexCaseId, facility)
                    .orElseThrow(() -> new AccessDeniedException("Index case unavailable"));
            if (!indexCaseId.equals(parent.getId()) || !facility.equals(parent.getFacilityId())) {
                throw new AccessDeniedException("Unexpected index case scope");
            }
            List<ContactTracingLinkEntity> links = contactTracingRepository.findByIndexCaseId(indexCaseId);
            Set<UUID> seen = new HashSet<>();
            List<UUID> ids = new ArrayList<>();
            int recordedConverted = 0;
            for (ContactTracingLinkEntity link : links) {
                if (!indexCaseId.equals(link.getIndexCaseId())) {
                    throw new AccessDeniedException("Unexpected contact link scope");
                }
                if (link.getId() == null || !seen.add(link.getId())) {
                    throw new IllegalStateException("Incomplete or duplicate contact link evidence");
                }
                ids.add(link.getId());
                if ("SYMPTOMATIC_CONVERTED".equalsIgnoreCase(link.getFollowUpStatus())) recordedConverted++;
            }
            return new ContactTracingNetworkSummary(indexCaseId, ids.size(), null, null, null,
                    List.copyOf(ids), recordedConverted, "RECORDED_LINKS_ONLY_RISK_AND_ATTACK_RATE_UNVERIFIED");
        }
    }

    @RestController
    @RequestMapping("/api/v1/disease-surveillance")
    @Tag(name = "WHO IDSR Disease Surveillance & Epidemic Intelligence", description = "Facility-scoped recorded case and contact-link review; unverified metrics are unavailable")
    public static class IdsrEpidemicIntelligenceController {

        private final IdsrEpidemicIntelligenceService intelligenceService;

        public IdsrEpidemicIntelligenceController(IdsrEpidemicIntelligenceService intelligenceService) {
            this.intelligenceService = intelligenceService;
        }

        @GetMapping("/epidemic-intelligence/{districtCode}")
        @PreAuthorize("hasAuthority('PERM_surveillance:report') or hasAuthority('PERM_dhis2:export')")
        @Operation(summary = "Review recorded facility cases for an authorized district")
        public DistrictEpidemicBulletin getDistrictBulletin(@PathVariable String districtCode) {
            return intelligenceService.generateDistrictBulletin(districtCode);
        }

        @GetMapping("/contact-tracing-network/{indexCaseId}")
        @PreAuthorize("hasAuthority('PERM_surveillance:report')")
        @Operation(summary = "Review recorded contact links for an authorized index case")
        public ContactTracingNetworkSummary getContactNetwork(@PathVariable UUID indexCaseId) {
            return intelligenceService.analyzeContactTracingRing(indexCaseId);
        }
    }
}
