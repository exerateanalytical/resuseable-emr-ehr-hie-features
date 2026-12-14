package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.CarePlanPathwayService;
import com.opeshealth.healthcore.quickstart.service.CarePlanPathwayService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CarePlanEvidenceScopeRegressionTest {
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final CarePlanPathwayService service = new CarePlanPathwayService();

    @AfterEach
    void cleanup() { FacilityContext.clear(); }

    private EnrollCarePlanRequest request(UUID facility) {
        return new EnrollCarePlanRequest(facility, patient, ClinicalPathwayCode.TB_DOT,
                "synthetic-clinician", LocalDate.of(2026, 1, 1));
    }

    @Test
    void missingOrForeignScopeCannotEnrollOrRead() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.enrollPatientInPathway(request(a)));
        assertThrows(AccessDeniedException.class, () -> service.listPatientCarePlans(patient));
        assertThrows(AccessDeniedException.class, () -> service.evaluatePatientCareGaps(patient, null));
        assertThrows(AccessDeniedException.class, () -> service.completeCarePlanTask(UUID.randomUUID(), UUID.randomUUID(), "synthetic"));
        FacilityContext.setFacilityId(a);
        assertThrows(AccessDeniedException.class, () -> service.enrollPatientInPathway(request(b)));
        assertEquals(a, service.enrollPatientInPathway(request(null)).facilityId());
    }

    @Test
    void foreignPlanCannotBeReadOrCompleted() {
        FacilityContext.setFacilityId(a);
        var plan = service.enrollPatientInPathway(request(a));
        var task = plan.tasks().getFirst();
        FacilityContext.setFacilityId(b);
        assertTrue(service.listPatientCarePlans(patient).isEmpty());
        assertTrue(service.listPatientCarePlans(null).isEmpty());
        assertEquals(0, service.evaluatePatientCareGaps(patient, LocalDate.of(2026, 6, 1)).activeCarePlansCount());
        assertThrows(NoSuchElementException.class, () -> service.completeCarePlanTask(plan.carePlanId(), task.taskId(), "synthetic"));
        FacilityContext.setFacilityId(a);
        assertEquals(1, service.evaluatePatientCareGaps(patient, LocalDate.of(2026, 6, 1)).overdueCareGapsCount());
        assertEquals("requested", service.listPatientCarePlans(patient).getFirst().tasks().getFirst().status());
    }

    @Test
    void taskCompletionDoesNotProveClinicalGoalAndReplayPreservesFirstCompletion() {
        FacilityContext.setFacilityId(a);
        var plan = service.enrollPatientInPathway(request(a));
        var task = plan.tasks().getFirst();
        var first = service.completeCarePlanTask(plan.carePlanId(), task.taskId(), "synthetic-first");
        assertEquals("completed", first.tasks().getFirst().status());
        assertNotNull(first.tasks().getFirst().completedAt());
        assertEquals("in-progress", first.goals().getFirst().achievementStatus());
        var replay = service.completeCarePlanTask(plan.carePlanId(), task.taskId(), "synthetic-replay");
        assertEquals(first.tasks(), replay.tasks());
        assertEquals(first.goals(), replay.goals());
        assertEquals(0, service.evaluatePatientCareGaps(patient, LocalDate.of(2026, 6, 1)).openTasksCount());
    }
}
