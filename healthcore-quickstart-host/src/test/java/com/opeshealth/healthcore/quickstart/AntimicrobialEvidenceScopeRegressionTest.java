package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.AntimicrobialStewardshipService;
import com.opeshealth.healthcore.quickstart.service.AntimicrobialStewardshipService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AntimicrobialEvidenceScopeRegressionTest {
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final AntimicrobialStewardshipService service = new AntimicrobialStewardshipService();

    @AfterEach
    void clearContext() {
        FacilityContext.clear();
    }

    private MicrobiologyIsolateRequest isolate(UUID facility, SusceptibilityInterpretation interpretation, double mic) {
        return new MicrobiologyIsolateRequest(facility, patient, "Synthetic specimen",
                "Staphylococcus aureus", "3092008", "Oxacillin", mic, interpretation, false);
    }

    private AntibioticStewardshipOrderRequest order(UUID facility) {
        return new AntibioticStewardshipOrderRequest(facility, patient, "Colistin",
                "Synthetic test", 7, true, null, "synthetic-practitioner");
    }

    @Test
    void missingOrForeignFacilityCannotRecordOrReadEvidence() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.evaluateAntibioticOrder(order(a)));
        assertThrows(AccessDeniedException.class, () -> service.recordIsolateSusceptibility(isolate(a, SusceptibilityInterpretation.R, 8)));
        assertThrows(AccessDeniedException.class, () -> service.generateCumulativeAntibiogram(a));
        FacilityContext.setFacilityId(a);
        assertThrows(AccessDeniedException.class, () -> service.evaluateAntibioticOrder(order(b)));
        assertThrows(AccessDeniedException.class, () -> service.recordIsolateSusceptibility(isolate(b, SusceptibilityInterpretation.R, 8)));
        assertThrows(AccessDeniedException.class, () -> service.generateCumulativeAntibiogram(b));
        assertThrows(IllegalStateException.class, () -> service.generateCumulativeAntibiogram(null));
    }

    @Test
    void omittedFacilityUsesOnlyActiveScopeAcrossWritesAndReport() {
        FacilityContext.setFacilityId(a);
        assertEquals(a, service.evaluateAntibioticOrder(order(null)).facilityId());
        assertEquals(a, service.recordIsolateSusceptibility(isolate(null, SusceptibilityInterpretation.R, 8)).facilityId());
        FacilityContext.setFacilityId(b);
        assertThrows(IllegalStateException.class, () -> service.generateCumulativeAntibiogram(null));
        service.recordIsolateSusceptibility(isolate(null, SusceptibilityInterpretation.S, 1));
        var reportB = service.generateCumulativeAntibiogram(null);
        assertEquals(b, reportB.facilityId());
        assertEquals(1, reportB.totalIsolatesAnalyzed());
        assertEquals(100.0, reportB.susceptibilityMatrix().getFirst().percentSusceptible());
        FacilityContext.setFacilityId(a);
        var reportA = service.generateCumulativeAntibiogram(null);
        assertEquals(a, reportA.facilityId());
        assertEquals(1, reportA.totalIsolatesAnalyzed());
        assertEquals(0.0, reportA.susceptibilityMatrix().getFirst().percentSusceptible());
        assertEquals(1, reportA.mdroIsolatesCount());
    }

    @Test
    void missingInterpretationAndInvalidMicCannotBecomeSusceptibleEvidence() {
        FacilityContext.setFacilityId(a);
        assertThrows(IllegalArgumentException.class, () -> service.recordIsolateSusceptibility(isolate(a, null, 1)));
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1}) {
            assertThrows(IllegalArgumentException.class, () -> service.recordIsolateSusceptibility(isolate(a, SusceptibilityInterpretation.S, invalid)));
        }
        assertThrows(IllegalStateException.class, () -> service.generateCumulativeAntibiogram(a));
    }
}
