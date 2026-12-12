package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ImmunizationRecordEntity;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ChronicCascadeEntity;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ChronicCascadeRepository;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ImmunizationRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.ProgramsImmunizationStarter.*;
import org.junit.jupiter.api.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProgramsImmunizationStarterTest {
    private final UUID facility = UUID.randomUUID(), patient = UUID.randomUUID();
    private final ImmunizationRepository immRepo = mock(ImmunizationRepository.class);
    private final ChronicCascadeRepository cascadeRepo = mock(ChronicCascadeRepository.class);
    private final ProgramReadAuthority authority = mock(ProgramReadAuthority.class);
    private final PublicHealthService publicHealth = mock(PublicHealthService.class);
    private final WhoEpiAndChronicCascadeService service =
            new WhoEpiAndChronicCascadeService(publicHealth, immRepo, cascadeRepo, authority);

    @BeforeEach
    void scope() {
        FacilityContext.setFacilityId(facility);
        var actor = new UsernamePasswordAuthenticationToken("synthetic-reader", "unused", List.of(
                new SimpleGrantedAuthority("PERM_patient:read"), new SimpleGrantedAuthority("PERM_program:manage")));
        SecurityContextHolder.getContext().setAuthentication(actor);
        when(authority.mayReadPatient(actor, facility, patient)).thenReturn(true);
        when(authority.mayReadHivSnapshot(actor, facility)).thenReturn(true);
    }

    @AfterEach
    void cleanup() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    private ImmunizationRecordEntity dose(int n, LocalDate due) {
        var row = new ImmunizationRecordEntity();
        row.setFacilityId(facility);
        row.setPatientId(patient);
        row.setCvxCode("synthetic-vaccine");
        row.setDoseNumber(n);
        row.setNextDueDate(due);
        return row;
    }

    private ChronicCascadeEntity hiv(String status, Integer load) {
        var row = new ChronicCascadeEntity();
        row.setFacilityId(facility);
        row.setPatientId(UUID.randomUUID());
        row.setProgramCode("HIV_ART");
        row.setRegimen("synthetic-regimen");
        row.setOutcomeStatus(status);
        row.setViralLoadCopiesMl(load);
        return row;
    }

    @Test
    void evaluatesRecordedDueDateAndEmptySnapshotWithoutFalseSuccess() {
        var old = LocalDate.now(ZoneId.of("Africa/Douala")).minusDays(15);
        when(immRepo.findByFacilityIdAndPatientId(facility, patient)).thenReturn(List.of(dose(1, old)));
        when(cascadeRepo.findByFacilityIdAndProgramCode(facility, "HIV_ART")).thenReturn(List.of());
        var schedule = service.evaluatePatientEpiSchedule(patient);
        assertEquals(1, schedule.totalDosesRecorded());
        assertTrue(schedule.defaulterFollowUpRequired());
        assertFalse(schedule.overdueCatchUpVaccines().isEmpty());
        var metrics = service.calculateUnaidsCascadeMetrics("HIV_ART");
        assertEquals(0, metrics.enrolledPatients());
        assertNull(metrics.viralSuppressionRatePercent());
        verify(immRepo, never()).findAll();
        verify(cascadeRepo, never()).findAll();
    }

    @Test
    void laterRecordedDoseSupersedesOldDueDateAndMissingDateIsNotInvented() {
        var old = LocalDate.now(ZoneId.of("Africa/Douala")).minusDays(30);
        when(immRepo.findByFacilityIdAndPatientId(facility, patient)).thenReturn(List.of(dose(2, null), dose(1, old)));
        var schedule = service.evaluatePatientEpiSchedule(patient);
        assertEquals(2, schedule.totalDosesRecorded());
        assertTrue(schedule.overdueCatchUpVaccines().isEmpty());
        assertFalse(schedule.defaulterFollowUpRequired());
    }

    @Test
    void rejectsMissingAuthorityAuthenticationFacilityAndPatientPermissionBeforeQuery() {
        var unconfigured = new WhoEpiAndChronicCascadeService(publicHealth, immRepo, cascadeRepo);
        assertThrows(AccessDeniedException.class, () -> unconfigured.evaluatePatientEpiSchedule(patient));
        assertThrows(AccessDeniedException.class, () -> service.evaluatePatientEpiSchedule(UUID.randomUUID()));
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class, () -> service.calculateUnaidsCascadeMetrics("HIV_ART"));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.evaluatePatientEpiSchedule(patient));
        verifyNoInteractions(immRepo, cascadeRepo);
    }

    @Test
    void rejectsForeignAndAmbiguousDoseEvidence() {
        var foreign = dose(1, null);
        foreign.setFacilityId(UUID.randomUUID());
        when(immRepo.findByFacilityIdAndPatientId(facility, patient)).thenReturn(List.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.evaluatePatientEpiSchedule(patient));
        when(immRepo.findByFacilityIdAndPatientId(facility, patient)).thenReturn(List.of(dose(1, null), dose(1, null)));
        assertThrows(IllegalStateException.class, () -> service.evaluatePatientEpiSchedule(patient));
    }

    @Test
    void countsOnlyRecordedActiveTreatmentAndValidLoadsWithMissingLoadsInDenominator() {
        when(cascadeRepo.findByFacilityIdAndProgramCode(facility, "HIV_ART")).thenReturn(List.of(
                hiv("ACTIVE", 49), hiv("SUPPRESSED", 999), hiv("ACTIVE", 1000),
                hiv("ACTIVE", null), hiv("LTFU", 10)));
        var m = service.calculateUnaidsCascadeMetrics("HIV_ART");
        assertEquals(5, m.enrolledPatients());
        assertEquals(4, m.activeOnArtOrTreatment());
        assertEquals(2, m.viralLoadSuppressedBelow1000());
        assertEquals(1, m.undetectableBelow50());
        assertEquals(1, m.requiringEnhancedAdherenceCounseling());
        assertEquals(50.0, m.viralSuppressionRatePercent().doubleValue());
    }

    @Test
    void rejectsForeignProgramDuplicateSubjectsNegativeLoadsAndUnsupportedProgram() {
        var foreign = hiv("ACTIVE", 20);
        foreign.setFacilityId(UUID.randomUUID());
        when(cascadeRepo.findByFacilityIdAndProgramCode(facility, "HIV_ART")).thenReturn(List.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.calculateUnaidsCascadeMetrics("HIV_ART"));
        var row = hiv("ACTIVE", 20);
        when(cascadeRepo.findByFacilityIdAndProgramCode(facility, "HIV_ART")).thenReturn(List.of(row, row));
        assertThrows(IllegalStateException.class, () -> service.calculateUnaidsCascadeMetrics("HIV_ART"));
        when(cascadeRepo.findByFacilityIdAndProgramCode(facility, "HIV_ART")).thenReturn(List.of(hiv("ACTIVE", -1)));
        assertThrows(IllegalStateException.class, () -> service.calculateUnaidsCascadeMetrics("HIV_ART"));
        assertThrows(IllegalArgumentException.class, () -> service.calculateUnaidsCascadeMetrics("TB_DOT"));
    }
}
