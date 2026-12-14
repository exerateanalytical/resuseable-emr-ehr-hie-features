package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.BiomedMaintenanceEntity;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.ColdChainTelemetryEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.BiomedMaintenanceRepository;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.ColdChainRepository;
import com.opeshealth.healthcore.starters.BiomedicalColdChainStarter.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BiomedicalColdChainStarterTest {

    @AfterEach
    void clearScope() { FacilityContext.clear(); }

    @Test
    void detectsThermalExcursionAndOverdueBiomedicalCalibration() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);
        ColdChainRepository coldRepo = mock(ColdChainRepository.class);
        BiomedMaintenanceRepository biomedRepo = mock(BiomedMaintenanceRepository.class);

        ColdChainTelemetryEntity reading = new ColdChainTelemetryEntity();
        reading.setFacilityId(facId);
        reading.setEquipmentTag("FRIDGE-EPI-01");
        reading.setTempCelsius(new BigDecimal("11.4"));
        reading.setExcursionAlert(true);
        when(coldRepo.findByFacilityIdAndEquipmentTag(facId, "FRIDGE-EPI-01")).thenReturn(List.of(reading));

        BiomedMaintenanceEntity asset = new BiomedMaintenanceEntity();
        asset.setFacilityId(facId);
        asset.setEquipmentTag("VENT-ICU-01");
        asset.setCalibrationDueOn(LocalDate.now(java.time.ZoneId.of("Africa/Douala")).minusDays(5));
        when(biomedRepo.findByFacilityId(facId)).thenReturn(List.of(asset));

        BiomedicalColdChainGovernanceService service = new BiomedicalColdChainGovernanceService(
                mock(HospitalOpsService.class), coldRepo, biomedRepo);

        ColdChainStabilityReport report = service.analyzeSensorThermalStability("FRIDGE-EPI-01");
        assertEquals(1, report.heatExcursionReadingsAbove8C());
        assertTrue(report.vaccineLotQuarantineRequired());
        assertEquals("VVM_NOT_ASSESSED", report.vvmStageEstimate());

        BiomedicalComplianceSummary audit = service.auditFacilityBiomedicalCompliance(facId);
        assertEquals(1, audit.overdueCalibrationAssets());
        assertTrue(audit.overdueAssetTags().contains("VENT-ICU-01"));
    }

    @Test
    void noTelemetryAndLowExcursionRequireReviewWithoutInferredVvmStage() {
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        ColdChainRepository cold = mock(ColdChainRepository.class);
        var service = new BiomedicalColdChainGovernanceService(mock(HospitalOpsService.class),
                cold, mock(BiomedMaintenanceRepository.class));
        when(cold.findByFacilityIdAndEquipmentTag(facility, "FRIDGE")).thenReturn(List.of());
        var missing = service.analyzeSensorThermalStability("FRIDGE");
        assertTrue(missing.vaccineLotQuarantineRequired());
        assertNull(missing.meanTempCelsius());
        assertEquals("VVM_NOT_ASSESSED", missing.vvmStageEstimate());
        var reading = new ColdChainTelemetryEntity();
        reading.setTempCelsius(new BigDecimal("1.5"));
        when(cold.findByFacilityIdAndEquipmentTag(facility, "FRIDGE")).thenReturn(List.of(reading));
        var low = service.analyzeSensorThermalStability("FRIDGE");
        assertTrue(low.vaccineLotQuarantineRequired());
        assertEquals(0, low.freezeExcursionReadingsBelow05C());
        assertEquals("VVM_NOT_ASSESSED", low.vvmStageEstimate());
        verify(cold, never()).findAll();
    }

    @Test
    void operationalStatusAndFutureDueDateAreNotCalibrationEvidence() {
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        var asset = new BiomedMaintenanceEntity();
        asset.setEquipmentTag("TEST-01");
        asset.setCalibrationDueOn(LocalDate.now(java.time.ZoneId.of("Africa/Douala")).plusDays(10));
        asset.setStatus("OPERATIONAL");
        BiomedMaintenanceRepository biomed = mock(BiomedMaintenanceRepository.class);
        when(biomed.findByFacilityId(facility)).thenReturn(List.of(asset));
        var service = new BiomedicalColdChainGovernanceService(mock(HospitalOpsService.class),
                mock(ColdChainRepository.class), biomed);
        var summary = service.auditFacilityBiomedicalCompliance(null);
        assertEquals(facility, summary.facilityId());
        assertEquals(1, summary.totalTrackedAssets());
        assertEquals(0, summary.calibrationCompliantAssets());
        assertEquals(0, summary.overdueCalibrationAssets());
        assertEquals(0.0, summary.compliancePercentage());
        verify(biomed, never()).findAll();
    }

    @Test
    void missingOrMismatchedFacilityIsDeniedBeforeRepositoryAccess() {
        FacilityContext.clear();
        ColdChainRepository cold = mock(ColdChainRepository.class);
        BiomedMaintenanceRepository biomed = mock(BiomedMaintenanceRepository.class);
        var service = new BiomedicalColdChainGovernanceService(mock(HospitalOpsService.class), cold, biomed);
        assertThrows(AccessDeniedException.class, () -> service.analyzeSensorThermalStability("FRIDGE"));
        assertThrows(AccessDeniedException.class, () -> service.auditFacilityBiomedicalCompliance(null));
        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.auditFacilityBiomedicalCompliance(UUID.randomUUID()));
        verifyNoInteractions(cold, biomed);
    }

}
