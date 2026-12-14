package com.opeshealth.healthcore.scheduling;

import com.opeshealth.healthcore.scheduling.domain.SchedulingEntities.*;
import com.opeshealth.healthcore.scheduling.service.SchedulingService;
import com.opeshealth.healthcore.scheduling.service.SchedulingService.*;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SchedulingServiceTest {

    private ResourceCalendarRepository calendarRepo;
    private AppointmentTypeRepository typeRepo;
    private ScheduledAppointmentRepository apptRepo;
    private WaitlistRepository waitlistRepo;
    private SchedulingService service;

    @BeforeEach
    void setUp() {
        calendarRepo = mock(ResourceCalendarRepository.class);
        typeRepo = mock(AppointmentTypeRepository.class);
        apptRepo = mock(ScheduledAppointmentRepository.class);
        waitlistRepo = mock(WaitlistRepository.class);
        when(calendarRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(typeRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(apptRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(waitlistRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new SchedulingService(calendarRepo, typeRepo, apptRepo, waitlistRepo, mock(ClinicalAuditService.class));
    }

    @Test
    void booksChecksInCancelsAndSurfacesWaitlistCandidates() {
        UUID facId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();

        ResourceCalendarEntity cal = service.createCalendar(facId, new CreateCalendarRequest(
                "OPD", ResourceKind.PROVIDER, "DR-01", "Dr. Mballa Clinic", 20, 1));
        when(calendarRepo.findByIdAndFacilityId(cal.getId(), facId)).thenReturn(Optional.of(cal));
        when(apptRepo.findOverlappingBookings(eq(facId), eq(cal.getId()),
                eq(Set.of(AppointmentStatus.BOOKED, AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS)),
                any(), any())).thenReturn(List.of());

        Instant start = Instant.now().plus(2, ChronoUnit.HOURS);
        Instant end = start.plus(20, ChronoUnit.MINUTES);
        ScheduledAppointmentEntity appt = service.bookAppointment(facId,
                new BookAppointmentRequest(cal.getId(), null, patientId, "CONSULT", start, end, "Follow-up"),
                "clerk.1");
        assertEquals(AppointmentStatus.BOOKED, appt.getStatus());

        // Double booking conflict rejected when maxConcurrentBookings=1
        when(apptRepo.findOverlappingBookings(eq(facId), eq(cal.getId()),
                eq(Set.of(AppointmentStatus.BOOKED, AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS)),
                any(), any())).thenReturn(List.of(appt));
        ResponseStatusException conflict = assertThrows(ResponseStatusException.class, () -> service.bookAppointment(facId,
                new BookAppointmentRequest(cal.getId(), null, UUID.randomUUID(), "CONSULT", start, end, "Overlap"),
                "clerk.1"));
        assertEquals(409, conflict.getStatusCode().value());

        // Check-in issues queue token
        when(apptRepo.findByIdAndFacilityId(appt.getId(), facId)).thenReturn(Optional.of(appt));
        ScheduledAppointmentEntity checkedIn = service.checkIn(facId, appt.getId());
        assertEquals(AppointmentStatus.CHECKED_IN, checkedIn.getStatus());
        assertNotNull(checkedIn.getQueueTokenNumber());

        // Cancel surfaces waitlist candidate
        AppointmentWaitlistEntity wait = new AppointmentWaitlistEntity();
        wait.setFacilityId(facId);
        wait.setCalendarId(cal.getId());
        wait.setPatientId(UUID.randomUUID());
        wait.setPreferredFrom(start.minus(1, ChronoUnit.HOURS));
        wait.setPreferredUntil(end.plus(1, ChronoUnit.HOURS));
        when(waitlistRepo.findByFacilityIdAndCalendarIdAndStatusOrderByPriorityRankAscCreatedAtAsc(
                facId, cal.getId(), WaitlistStatus.WAITING)).thenReturn(List.of(wait));
        CancellationOutcome outcome = service.cancelAppointment(facId, appt.getId(), "Patient rescheduled", "clerk.1");
        assertEquals(AppointmentStatus.CANCELLED, outcome.cancelledAppointment().getStatus());
        assertEquals(1, outcome.waitlistCandidates().size());
    }

    @Test
    void rejectsMissingAndForeignAppointmentScopeBeforeMutation() {
        UUID facility = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        assertThrows(AccessDeniedException.class, () -> service.checkIn(null, id));
        verifyNoInteractions(apptRepo);

        ScheduledAppointmentEntity foreign = new ScheduledAppointmentEntity();
        foreign.setId(id);
        foreign.setFacilityId(UUID.randomUUID());
        when(apptRepo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.checkIn(facility, id));
        assertThrows(AccessDeniedException.class, () -> service.cancelAppointment(facility, id, "synthetic", "clerk"));
        assertEquals(AppointmentStatus.BOOKED, foreign.getStatus());
        verify(apptRepo, never()).save(any());
        verifyNoInteractions(waitlistRepo);
    }

    @Test
    void rejectsWrongCalendarIdentityAndInactiveRoom() {
        UUID facility = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        UUID requested = UUID.randomUUID();
        Instant start = Instant.parse("2030-01-01T10:00:00Z");
        Instant end = start.plus(20, ChronoUnit.MINUTES);
        ResourceCalendarEntity primary = new ResourceCalendarEntity();
        primary.setFacilityId(facility);
        when(calendarRepo.findByIdAndFacilityId(requested, facility)).thenReturn(Optional.of(primary));
        assertThrows(AccessDeniedException.class, () -> service.bookAppointment(facility,
                new BookAppointmentRequest(requested, null, patient, "CONSULT", start, end, "synthetic"), "clerk"));
        primary.setId(requested);
        primary.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class, () -> service.bookAppointment(facility,
                new BookAppointmentRequest(requested, null, patient, "CONSULT", start, end, "synthetic"), "clerk"));
        primary.setFacilityId(facility);
        ResourceCalendarEntity room = new ResourceCalendarEntity();
        room.setFacilityId(facility);
        room.setActive(false);
        when(calendarRepo.findByIdAndFacilityId(room.getId(), facility)).thenReturn(Optional.of(room));
        when(apptRepo.findOverlappingBookings(eq(facility), eq(requested), any(), eq(start), eq(end)))
                .thenReturn(List.of());
        assertThrows(IllegalStateException.class, () -> service.bookAppointment(facility,
                new BookAppointmentRequest(requested, room.getId(), patient, "CONSULT", start, end, "synthetic"), "clerk"));
        verify(apptRepo, never()).save(any());
    }

    @Test
    void rejectsForeignWaitlistBeforeCancellation() {
        UUID facility = UUID.randomUUID();
        ScheduledAppointmentEntity appointment = new ScheduledAppointmentEntity();
        appointment.setFacilityId(facility);
        appointment.setCalendarId(UUID.randomUUID());
        appointment.setPatientId(UUID.randomUUID());
        Instant start = Instant.parse("2030-01-01T10:00:00Z");
        appointment.setScheduledStart(start);
        appointment.setScheduledEnd(start.plus(20, ChronoUnit.MINUTES));
        when(apptRepo.findByIdAndFacilityId(appointment.getId(), facility)).thenReturn(Optional.of(appointment));
        AppointmentWaitlistEntity foreign = new AppointmentWaitlistEntity();
        foreign.setFacilityId(UUID.randomUUID());
        foreign.setCalendarId(appointment.getCalendarId());
        foreign.setPreferredFrom(start.minus(1, ChronoUnit.HOURS));
        foreign.setPreferredUntil(start.plus(1, ChronoUnit.HOURS));
        when(waitlistRepo.findByFacilityIdAndCalendarIdAndStatusOrderByPriorityRankAscCreatedAtAsc(
                facility, appointment.getCalendarId(), WaitlistStatus.WAITING)).thenReturn(List.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.cancelAppointment(
                facility, appointment.getId(), "synthetic", "clerk"));
        assertEquals(AppointmentStatus.BOOKED, appointment.getStatus());
        verify(apptRepo, never()).save(any());
    }
}
