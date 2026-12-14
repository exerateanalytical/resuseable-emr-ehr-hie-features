package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.PractitionerCredentialEntity;
import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.WorkforceRosterEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.CredentialRepository;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.WorkforceRosterRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.WorkforceRosterStarter.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkforceRosterStarterTest {
    private final UUID facility = UUID.randomUUID();
    private final LocalDate day = LocalDate.of(2030, 6, 1);
    private final CredentialRepository credentials = mock(CredentialRepository.class);
    private final WorkforceRosterRepository rosters = mock(WorkforceRosterRepository.class);
    private final HospitalOpsService ops = mock(HospitalOpsService.class);
    private final WorkforceCredentialAndRosterService service =
            new WorkforceCredentialAndRosterService(ops, credentials, rosters);

    @BeforeEach void scope() { FacilityContext.setFacilityId(facility); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private PractitionerCredentialEntity credential(UUID scope, LocalDate expiry) {
        var c = new PractitionerCredentialEntity();
        c.setFacilityId(scope);
        c.setPractitionerId("synthetic-clinician");
        c.setLicenseNumber("SYNTHETIC-LICENSE");
        c.setRegulatoryCouncil("SYNTHETIC-COUNCIL");
        c.setExpiresOn(expiry);
        return c;
    }

    private VerifiedShiftAssignmentRequest request(UUID scope, String shift, boolean escalation) {
        return new VerifiedShiftAssignmentRequest(scope, "synthetic-clinician", "ICU", day, shift, escalation);
    }

    @Test void blocksUnlicensedAndExpiredAndAssignsValidRecordedCredential() {
        assertThrows(SecurityException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        var c = credential(facility, day.minusDays(1));
        when(credentials.findByFacilityIdAndPractitionerId(facility, "synthetic-clinician")).thenReturn(Optional.of(c));
        assertThrows(SecurityException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        c.setExpiresOn(day);
        when(rosters.findByFacilityIdAndShiftDate(facility, day.minusDays(1))).thenReturn(List.of());
        when(rosters.save(any())).thenAnswer(i -> i.getArgument(0));
        var shift = service.assignVerifiedClinicalShift(request(facility, "DAY", false));
        assertEquals(facility, shift.getFacilityId());
        assertEquals("synthetic-clinician", shift.getPractitionerId());
        assertEquals("ICU", shift.getDepartmentCode());
        assertEquals(day, shift.getShiftDate());
        assertEquals("DAY", shift.getShiftType());
        verify(rosters, times(1)).save(any());
    }

    @Test void deniesMissingOrForeignScopeBeforeRepositoryAccess() {
        assertThrows(AccessDeniedException.class, () -> service.assignVerifiedClinicalShift(request(UUID.randomUUID(), "DAY", false)));
        assertThrows(AccessDeniedException.class, () -> service.auditFacilityCredentials(UUID.randomUUID()));
        assertThrows(AccessDeniedException.class, () -> service.auditFacilityCredentials(null));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        assertThrows(AccessDeniedException.class, () -> service.auditFacilityCredentials(facility));
        verifyNoInteractions(credentials, rosters, ops);
    }

    @Test void deniesSuspendedIncompleteOrMismatchedCredentials() {
        var c = credential(facility, day.plusDays(1));
        when(credentials.findByFacilityIdAndPractitionerId(facility, "synthetic-clinician")).thenReturn(Optional.of(c));
        c.setSuspended(true);
        assertThrows(SecurityException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        c.setSuspended(false);
        c.setRegulatoryCouncil(null);
        assertThrows(SecurityException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        c.setRegulatoryCouncil("SYNTHETIC-COUNCIL");
        c.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        verifyNoInteractions(rosters);
    }

    @Test void blocksNightTurnaroundForDayAndMorningAndRejectsForeignRosterResult() {
        when(credentials.findByFacilityIdAndPractitionerId(facility, "synthetic-clinician"))
                .thenReturn(Optional.of(credential(facility, day.plusDays(1))));
        var night = new WorkforceRosterEntity();
        night.setFacilityId(facility);
        night.setPractitionerId("synthetic-clinician");
        night.setShiftType("NIGHT");
        night.setShiftDate(day.minusDays(1));
        when(rosters.findByFacilityIdAndShiftDate(facility, day.minusDays(1))).thenReturn(List.of(night));
        assertThrows(IllegalStateException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        assertThrows(IllegalStateException.class, () -> service.assignVerifiedClinicalShift(request(facility, "MORNING", false)));
        night.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", false)));
        verify(rosters, never()).save(any());
    }

    @Test void refusesUnsupportedEscalationRatherThanDiscardingIt() {
        assertThrows(IllegalArgumentException.class, () -> service.assignVerifiedClinicalShift(request(facility, "DAY", true)));
        assertThrows(IllegalArgumentException.class, () -> service.assignVerifiedClinicalShift(request(facility, "UNKNOWN", false)));
        verifyNoInteractions(credentials, rosters);
    }

    @Test void auditUsesScopedQueryAndRejectsUnexpectedResults() {
        var c = credential(facility, LocalDate.now().plusDays(10));
        when(credentials.findByFacilityId(facility)).thenReturn(List.of(c));
        var audit = service.auditFacilityCredentials(facility);
        assertEquals(facility, audit.facilityId());
        assertEquals(1, audit.totalPractitioners());
        assertEquals(1, audit.activeValidCredentials());
        assertEquals(1, audit.expiringWithin30Days());
        c.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.auditFacilityCredentials(facility));
        verify(credentials, never()).findAll();
    }
}
