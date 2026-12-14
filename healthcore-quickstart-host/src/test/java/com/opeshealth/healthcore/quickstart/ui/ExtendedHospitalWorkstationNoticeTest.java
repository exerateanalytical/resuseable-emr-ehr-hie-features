package com.opeshealth.healthcore.quickstart.ui;

import com.opeshealth.healthcore.analytics.domain.AnalyticsEntities.ClinicalQualityMeasureEntity;
import com.opeshealth.healthcore.analytics.domain.AnalyticsEntities.CohortExportRequestEntity;
import com.opeshealth.healthcore.emergency.domain.EmergencyNursingEntities.News2ObservationEntity;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Synthetic presentation contract tests; not clinical validation or workflow acceptance. */
class ExtendedHospitalWorkstationNoticeTest {
    @Test void rendersRecordedNews2WithoutRecomputingClinicalScore() {
        News2ObservationEntity observation = new News2ObservationEntity();
        observation.setTotalScore(7);
        observation.setRiskBand("SYNTHETIC_HIGH");
        assertEquals("Recorded NEWS2=7 (SYNTHETIC_HIGH).",
                ExtendedHospitalWorkstationController.news2Notice(observation));
    }

    @Test void rendersPersistedComplianceRateWithoutRecalculatingIt() {
        ClinicalQualityMeasureEntity measure = new ClinicalQualityMeasureEntity();
        measure.setMeasureCode("SYNTHETIC");
        measure.setComplianceRatePct(66.67);
        assertEquals("Recorded quality measure SYNTHETIC (66.67%).",
                ExtendedHospitalWorkstationController.qualityMeasureNotice(measure));
    }

    @Test void distinguishesRequestApprovalFromActualExportExecution() {
        CohortExportRequestEntity request = new CohortExportRequestEntity();
        request.setCohortName("Synthetic cohort");
        request.setApprovalStatus("PENDING_APPROVAL");
        assertEquals("Submitted de-identified cohort export request (PENDING_APPROVAL).",
                ExtendedHospitalWorkstationController.cohortRequestNotice(request));
        request.setApprovalStatus("APPROVED");
        assertEquals("Cohort export request 'Synthetic cohort' (APPROVED); no export execution confirmed.",
                ExtendedHospitalWorkstationController.cohortApprovalNotice(request));
    }
}
