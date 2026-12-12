package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.quickstart.domain.ObservationEntity;
import org.hl7.fhir.r4.model.Observation;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChartObservationEvidenceRegressionTest {
    @Test
    void preservesRecordedSystemCodeDisplayAndCorrectionStatus() {
        var entity = observation();
        entity.setCodeSystem("https://example.invalid/synthetic-codes");
        entity.setCodeDisplay("Synthetic result");
        entity.setCodeText("Recorded description");
        entity.setStatus("corrected");
        var result = FhirChartPortabilityService.toFhirObservation(entity);
        assertEquals(Observation.ObservationStatus.CORRECTED, result.getStatus());
        var coding = result.getCode().getCodingFirstRep();
        assertEquals(entity.getCodeSystem(), coding.getSystem());
        assertEquals(entity.getCode(), coding.getCode());
        assertEquals(entity.getCodeDisplay(), coding.getDisplay());
        assertEquals(entity.getCodeText(), result.getCode().getText());
    }

    @Test
    void doesNotInventLoincSystemOrHeartRateCode() {
        var entity = observation();
        var result = FhirChartPortabilityService.toFhirObservation(entity);
        var coding = result.getCode().getCodingFirstRep();
        assertFalse(coding.hasSystem());
        assertEquals("SYNTHETIC-01", coding.getCode());
        assertFalse(coding.hasDisplay());
    }

    @Test
    void rejectsMissingCodeRatherThanFabricatingClinicalEvidence() {
        var entity = observation();
        entity.setCode(null);
        assertThrows(IllegalArgumentException.class,
                () -> FhirChartPortabilityService.toFhirObservation(entity));
        entity.setCode(" ");
        assertThrows(IllegalArgumentException.class,
                () -> FhirChartPortabilityService.toFhirObservation(entity));
    }

    @Test
    void rejectsMissingStatusRatherThanMarkingFinal() {
        var entity = observation();
        entity.setStatus(null);
        assertThrows(IllegalArgumentException.class,
                () -> FhirChartPortabilityService.toFhirObservation(entity));
    }

    private static ObservationEntity observation() {
        var entity = new ObservationEntity();
        entity.setPatientId(UUID.randomUUID());
        entity.setCode("SYNTHETIC-01");
        entity.setStatus("preliminary");
        return entity;
    }
}
