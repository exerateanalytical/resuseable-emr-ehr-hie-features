package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ChwHouseholdEntity;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ChwVisitEntity;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.ChwHomeCareStarter.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChwHomeCareStarterTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final PublicHealthService phService = mock(PublicHealthService.class);
    private final ChwHouseholdRepository households = mock(ChwHouseholdRepository.class);
    private final ChwVisitRepository visits = mock(ChwVisitRepository.class);
    private final HomeCarePlanRepository plans = mock(HomeCarePlanRepository.class);
    private final ChwAssessmentAuthority authority = mock(ChwAssessmentAuthority.class);
    private final ChwHouseholdEntity household = new ChwHouseholdEntity();
    private final ChwIccmAndHomeCareTriageService service =
            new ChwIccmAndHomeCareTriageService(phService, households, visits, plans, authority);

    @BeforeEach
    void scope() {
        FacilityContext.setFacilityId(facility);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "synthetic-chw", "unused", List.of(new SimpleGrantedAuthority("PERM_chw:visit:write"))));
        household.setFacilityId(facility);
        household.setAssignedChwId("synthetic-chw");
    }

    @AfterEach
    void cleanup() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    private IccmPediatricTriageInput input() {
        return new IccmPediatricTriageInput(household.getId(), patient, 18, 54, 110, true, true, true);
    }

    private void allowHousehold() {
        when(households.findByIdAndFacilityId(household.getId(), facility)).thenReturn(Optional.of(household));
    }

    private ApprovedAssessment assessment(UUID scope, UUID subject, boolean urgent) {
        return new ApprovedAssessment(scope, household.getId(), subject, "synthetic-chw",
                "SEVERE_ACUTE_MALNUTRITION_RED_MUAC", true, urgent, List.of("SYNTHETIC APPROVED ACTION"));
    }

    @Test
    void persistsAuthorizedSevereAcuteMalnutritionAndFastBreathingReferral() {
        allowHousehold();
        when(authority.authorizeAndAssess(any(), eq(facility), eq(input())))
                .thenReturn(assessment(facility, patient, true));
        when(visits.save(any(ChwVisitEntity.class))).thenAnswer(i -> i.getArgument(0));

        IccmTriageOutcome outcome = service.evaluateIccmPediatricVisit(input());
        assertTrue(outcome.fastBreathingPneumoniaSuspected());
        assertTrue(outcome.urgentHospitalReferralRequired());
        assertNotNull(outcome.referralQrToken());
        assertFalse(outcome.recommendedCommunityTreatments().isEmpty());
        assertEquals("SEVERE_ACUTE_MALNUTRITION_RED_MUAC", outcome.nutritionalStatus());
        ArgumentCaptor<ChwVisitEntity> persisted = ArgumentCaptor.forClass(ChwVisitEntity.class);
        verify(visits).save(persisted.capture());
        ChwVisitEntity row = persisted.getValue();
        assertEquals(household.getId(), row.getHouseholdId());
        assertEquals(patient, row.getPatientId());
        assertEquals("synthetic-chw", row.getChwId());
        assertEquals("ICCM_UNDER5", row.getProgramType());
        assertEquals(Integer.valueOf(110), row.getMuacMm());
        assertTrue(row.isDangerSignsPresent());
        assertEquals(row.getReferralQrToken(), outcome.referralQrToken());
        assertEquals(row.getId(), outcome.visitId());
        verifyNoInteractions(phService, plans);
    }

    @Test
    void preservesObservedDangerSignsSeparatelyFromApprovedUrgentReferral() {
        allowHousehold();
        var observation = new IccmPediatricTriageInput(household.getId(), patient, 18, 54, 110, true, true, false);
        when(authority.authorizeAndAssess(any(), eq(facility), eq(observation)))
                .thenReturn(assessment(facility, patient, true));
        when(visits.save(any(ChwVisitEntity.class))).thenAnswer(i -> i.getArgument(0));
        IccmTriageOutcome result = service.evaluateIccmPediatricVisit(observation);
        ArgumentCaptor<ChwVisitEntity> row = ArgumentCaptor.forClass(ChwVisitEntity.class);
        verify(visits).save(row.capture());
        assertFalse(row.getValue().isDangerSignsPresent());
        assertTrue(result.urgentHospitalReferralRequired());
        assertNotNull(result.referralQrToken());
    }

    @Test
    void rejectsMissingAuthorityFacilityAndAuthenticationBeforePersistence() {
        var disabled = new ChwIccmAndHomeCareTriageService(phService, households, visits, plans);
        assertThrows(AccessDeniedException.class, () -> disabled.evaluateIccmPediatricVisit(input()));
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class, () -> service.evaluateIccmPediatricVisit(input()));
        scope();
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.evaluateIccmPediatricVisit(input()));
        verifyNoInteractions(households, authority, visits, phService);
    }

    @Test
    void rejectsForeignHouseholdAndForeignAssessmentWithoutWrites() {
        when(households.findByIdAndFacilityId(household.getId(), facility)).thenReturn(Optional.empty());
        assertThrows(AccessDeniedException.class, () -> service.evaluateIccmPediatricVisit(input()));
        verifyNoInteractions(authority);
        allowHousehold();
        household.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.evaluateIccmPediatricVisit(input()));
        verifyNoInteractions(authority);
        household.setFacilityId(facility);
        when(authority.authorizeAndAssess(any(), eq(facility), eq(input())))
                .thenReturn(assessment(facility, UUID.randomUUID(), true));
        assertThrows(AccessDeniedException.class, () -> service.evaluateIccmPediatricVisit(input()));
        verifyNoInteractions(visits, phService);
    }

    @Test
    void rejectsInvalidObservationsAndDangerSignDowngradeWithoutWrites() {
        assertThrows(IllegalArgumentException.class, () -> service.evaluateIccmPediatricVisit(
                new IccmPediatricTriageInput(household.getId(), patient, 60, 54, 110, true, true, true)));
        assertThrows(IllegalArgumentException.class, () -> service.evaluateIccmPediatricVisit(
                new IccmPediatricTriageInput(household.getId(), patient, 18, 0, null, false, false, false)));
        verifyNoInteractions(households, authority);
        allowHousehold();
        when(authority.authorizeAndAssess(any(), eq(facility), eq(input())))
                .thenReturn(assessment(facility, patient, false));
        assertThrows(AccessDeniedException.class, () -> service.evaluateIccmPediatricVisit(input()));
        verifyNoInteractions(visits, phService);
    }
}
