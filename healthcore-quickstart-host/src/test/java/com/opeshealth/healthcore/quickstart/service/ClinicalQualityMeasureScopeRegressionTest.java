package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static com.opeshealth.healthcore.quickstart.service.ClinicalQualityMeasureService.*;

class ClinicalQualityMeasureScopeRegressionTest {
    private static final UUID A = new UUID(0, 101);
    private static final UUID B = new UUID(0, 102);
    private static final String MEASURE = "CMS122-HBA1C-CONTROL";
    private final ClinicalQualityMeasureService service = new ClinicalQualityMeasureService();
    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private EvaluateMeasureRequest request(UUID facility, PatientMeasureEvidence... evidence) {
        return new EvaluateMeasureRequest(facility, LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 1), "summary", List.of(evidence));
    }
    private PatientMeasureEvidence evidence(double value, boolean excluded) {
        return new PatientMeasureEvidence(UUID.randomUUID(), true, excluded, false, value, null, "ALL");
    }

    @Test void callerCannotEstablishOrSwitchFacility() {
        assertThrows(AccessDeniedException.class, () -> service.evaluateMeasure(MEASURE, request(A, evidence(6, false))));
        FacilityContext.setFacilityId(A);
        assertThrows(AccessDeniedException.class, () -> service.evaluateMeasure(MEASURE, request(B, evidence(6, false))));
    }

    @Test void reportRetrievalRequiresOwningFacility() {
        FacilityContext.setFacilityId(A);
        var result = service.evaluateMeasure(MEASURE, request(null, evidence(6, false)));
        assertEquals(result, service.getMeasureReport(result.reportId()));
        FacilityContext.setFacilityId(B);
        assertThrows(NoSuchElementException.class, () -> service.getMeasureReport(result.reportId()));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.getMeasureReport(result.reportId()));
    }

    @Test void emptyOrFullyExcludedCohortCannotPublishFalseZero() {
        FacilityContext.setFacilityId(A);
        assertThrows(IllegalArgumentException.class, () -> service.evaluateMeasure(MEASURE, request(A)));
        assertThrows(IllegalArgumentException.class, () -> service.evaluateMeasure(MEASURE, request(A, evidence(8, true))));
    }

    @Test void actualZeroWithNonzeroDenominatorRemainsValid() {
        FacilityContext.setFacilityId(A);
        var result = service.evaluateMeasure(MEASURE, request(A, evidence(8, false)));
        assertEquals(1, result.denominatorCount());
        assertEquals(0, result.numeratorCount());
        assertEquals(0.0, result.performanceScorePercent());
        assertEquals(result, service.getMeasureReport(result.reportId()));
    }
}
