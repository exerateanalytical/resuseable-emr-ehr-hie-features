/*
 * =============================================================================
 * Opes HealthCore SDK — Biomedical Equipment & 2°C-8°C Cold-Chain Starter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.autoconfigure.HospitalOpsAutoConfiguration;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.BiomedMaintenanceEntity;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.ColdChainTelemetryEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.BiomedMaintenanceRepository;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.ColdChainRepository;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 ** Biomedical equipment due-date reporting and recorded cold-chain telemetry review.
 * Product-specific disposition and verified calibration require additional evidence.
 */
@AutoConfiguration(after = HospitalOpsAutoConfiguration.class)
public class BiomedicalColdChainStarter {

    public record ColdChainStabilityReport(
            String sensorId,
            int totalReadingsAnalyzed,
            BigDecimal minTempCelsius,
            BigDecimal maxTempCelsius,
            BigDecimal meanTempCelsius,
            int heatExcursionReadingsAbove8C,
            int freezeExcursionReadingsBelow05C,
            String vvmStageEstimate,
            boolean vaccineLotQuarantineRequired,
            String clinicalDirective
    ) {}

    public record BiomedicalComplianceSummary(
            UUID facilityId,
            int totalTrackedAssets,
            int calibrationCompliantAssets,
            int overdueCalibrationAssets,
            double compliancePercentage,
            List<String> overdueAssetTags
    ) {}

    @Bean
    @ConditionalOnMissingBean
    public BiomedicalColdChainGovernanceService biomedicalColdChainGovernanceService(
            HospitalOpsService hospitalOpsService,
            ColdChainRepository coldChainRepository,
            BiomedMaintenanceRepository biomedMaintenanceRepository) {
        return new BiomedicalColdChainGovernanceService(
                hospitalOpsService, coldChainRepository, biomedMaintenanceRepository);
    }

    @Bean
    @ConditionalOnMissingBean
    public BiomedicalColdChainGovernanceController biomedicalColdChainGovernanceController(
            BiomedicalColdChainGovernanceService governanceService) {
        return new BiomedicalColdChainGovernanceController(governanceService);
    }

    public static class BiomedicalColdChainGovernanceService {

        private static final BigDecimal MAX_SAFE_TEMP = new BigDecimal("8.0");
        private static final BigDecimal MIN_SAFE_TEMP = new BigDecimal("2.0");
        private static final BigDecimal FREEZE_DAMAGE_TEMP = new BigDecimal("0.5");

        private final HospitalOpsService hospitalOpsService;
        private final ColdChainRepository coldChainRepository;
        private final BiomedMaintenanceRepository biomedMaintenanceRepository;

        public BiomedicalColdChainGovernanceService(
                HospitalOpsService hospitalOpsService,
                ColdChainRepository coldChainRepository,
                BiomedMaintenanceRepository biomedMaintenanceRepository) {
            this.hospitalOpsService = Objects.requireNonNull(hospitalOpsService, "HospitalOpsService is required");
            this.coldChainRepository = Objects.requireNonNull(coldChainRepository, "ColdChainRepository is required");
            this.biomedMaintenanceRepository = Objects.requireNonNull(biomedMaintenanceRepository, "BiomedMaintenanceRepository is required");
        }

        /**
         * Analyzes historical 2°C–8°C telemetry readings for a refrigerator/freezer sensor,
         * flags missing readings or configured temperature excursions for review.
         * Does not infer VVM stage or product release.
         */
        @Transactional(readOnly = true)
        public ColdChainStabilityReport analyzeSensorThermalStability(String sensorId) {
            if (sensorId == null || sensorId.isBlank()) {
                throw new IllegalArgumentException("sensorId must not be empty");
            }
            UUID facilityId = activeFacility();
            // The persisted identifier is an equipment tag, not a separate sensor identifier.
            List<ColdChainTelemetryEntity> readings = coldChainRepository
                    .findByFacilityIdAndEquipmentTag(facilityId, sensorId.trim());
            BigDecimal min = null;
            BigDecimal max = null;
            BigDecimal sum = BigDecimal.ZERO;
            int heatExcursions = 0;
            int freezeExcursions = 0;
            int lowExcursions = 0;
            int valid = 0;
            for (ColdChainTelemetryEntity reading : readings) {
                BigDecimal temp = reading.getTempCelsius();
                if (temp == null) continue;
                valid++;
                min = min == null ? temp : min.min(temp);
                max = max == null ? temp : max.max(temp);
                sum = sum.add(temp);
                if (temp.compareTo(MAX_SAFE_TEMP) > 0) heatExcursions++;
                if (temp.compareTo(MIN_SAFE_TEMP) < 0) lowExcursions++;
                if (temp.compareTo(FREEZE_DAMAGE_TEMP) < 0) freezeExcursions++;
            }
            BigDecimal mean = valid == 0 ? null :
                    sum.divide(BigDecimal.valueOf(valid), 2, RoundingMode.HALF_UP);
            boolean incomplete = valid == 0 || valid != readings.size();
            boolean excursion = heatExcursions > 0 || lowExcursions > 0;
            boolean reviewRequired = incomplete || excursion;
            String directive = incomplete
                    ? "Missing or incomplete telemetry. Hold affected lots pending qualified review."
                    : excursion
                    ? "Recorded temperature outside configured 2–8°C range. Hold affected lots pending product-specific review."
                    : "Recorded readings within configured 2–8°C range; coverage and product suitability are not established.";
            // Temperature samples cannot establish a lot's observed VVM stage or disposition.
            return new ColdChainStabilityReport(sensorId, valid, min, max, mean,
                    heatExcursions, freezeExcursions, "VVM_NOT_ASSESSED", reviewRequired, directive);
        }

        /**
         * Reports calibration due dates for the active facility; verified calibration is not stored.
         */
        @Transactional(readOnly = true)
        @ClinicalAudit(action = "BIOMED_CALIBRATION_AUDIT", resourceType = "BiomedMaintenance")
        public BiomedicalComplianceSummary auditFacilityBiomedicalCompliance(UUID facilityId) {
            UUID active = activeFacility();
            if (facilityId != null && !active.equals(facilityId)) {
                throw new AccessDeniedException("Requested facility is outside active scope");
            }
            List<BiomedMaintenanceEntity> assets = biomedMaintenanceRepository.findByFacilityId(active);
            LocalDate today = LocalDate.now(java.time.ZoneId.of("Africa/Douala"));
            List<String> overdueTags = new ArrayList<>();
            for (BiomedMaintenanceEntity asset : assets) {
                LocalDate due = asset.getCalibrationDueOn();
                if (due != null && due.isBefore(today)) {
                    overdueTags.add(asset.getEquipmentTag());
                }
            }
            // A due date or operational status is not proof of calibration success.
            // Unverified assets = total - overdue - verified compliant (currently zero).
            return new BiomedicalComplianceSummary(active, assets.size(), 0,
                    overdueTags.size(), 0.0, List.copyOf(overdueTags));
        }

        private static UUID activeFacility() {
            return FacilityContext.getFacilityId().orElseThrow(
                    () -> new AccessDeniedException("Active facility scope required"));
        }
    }

    @RestController
    @RequestMapping("/api/v1/biomedical-coldchain")
    @Tag(name = "Biomedical PM & 2°C-8°C Cold-Chain Governance", description = "Recorded thermal excursions and calibration due-date evidence")
    public static class BiomedicalColdChainGovernanceController {

        private final BiomedicalColdChainGovernanceService governanceService;

        public BiomedicalColdChainGovernanceController(BiomedicalColdChainGovernanceService governanceService) {
            this.governanceService = governanceService;
        }

        @GetMapping("/excursion-analysis/{sensorId}")
        @PreAuthorize("hasAuthority('PERM_biomed:manage') or hasAuthority('PERM_pharmacy:inventory')")
        @Operation(summary = "Review recorded 2°C-8°C telemetry without inferring VVM stage")
        public ColdChainStabilityReport analyzeSensor(@PathVariable String sensorId) {
            return governanceService.analyzeSensorThermalStability(sensorId);
        }

        @GetMapping("/maintenance-compliance")
        @PreAuthorize("hasAuthority('PERM_biomed:manage') or hasAuthority('PERM_facility:manage')")
        @Operation(summary = "Report facility calibration due dates and unverified compliance")
        public BiomedicalComplianceSummary getComplianceSummary(@RequestParam(required = false) UUID facilityId) {
            return governanceService.auditFacilityBiomedicalCompliance(facilityId);
        }
    }
}
