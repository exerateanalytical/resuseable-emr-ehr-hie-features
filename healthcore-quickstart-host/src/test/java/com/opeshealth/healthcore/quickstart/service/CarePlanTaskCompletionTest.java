package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.quickstart.service.CarePlanPathwayService.ClinicalPathwayCode;
import com.opeshealth.healthcore.quickstart.service.CarePlanPathwayService.EnrollCarePlanRequest;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CarePlanTaskCompletionTest {
    @Test
    void completingEveryTaskPreservesThePatientGoalsAndClearsTaskGaps() {
        var service = new CarePlanPathwayService();
        var patient = UUID.randomUUID();
        var start = LocalDate.of(2025, 1, 2);
        var plan = service.enrollPatientInPathway(new EnrollCarePlanRequest(
                UUID.randomUUID(), patient, ClinicalPathwayCode.DIABETES_T2, "synthetic-clinician", start));
        var reviewDate = start.plusYears(1);

        assertFalse(plan.goals().isEmpty());
        assertFalse(plan.tasks().isEmpty());
        assertTrue(service.evaluatePatientCareGaps(patient, reviewDate).overdueCareGapsCount() > 0);

        for (var task : plan.tasks()) {
            var updated = service.completeCarePlanTask(plan.carePlanId(), task.taskId(), "synthetic-clinician");
            assertEquals(plan.goals(), updated.goals());
        }

        var saved = service.listPatientCarePlans(patient).getFirst();
        assertEquals(plan.goals(), saved.goals());
        assertTrue(saved.tasks().stream().allMatch(task -> "completed".equals(task.status())));
        assertEquals(0, service.evaluatePatientCareGaps(patient, reviewDate).overdueCareGapsCount());
    }
}
