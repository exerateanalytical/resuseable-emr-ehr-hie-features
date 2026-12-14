package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.integrationops.domain.IntegrationOpsEntities.IntegrationMessageLedgerEntity;
import com.opeshealth.healthcore.integrationops.domain.IntegrationOpsEntities.PartnerConformanceProfileEntity;
import com.opeshealth.healthcore.integrationops.service.IntegrationOpsService;
import com.opeshealth.healthcore.integrationops.service.IntegrationOpsService.*;
import com.opeshealth.healthcore.revenueclaims.domain.RevenueCodingClaimsEntities.ClinicalCodingRecordEntity;
import com.opeshealth.healthcore.revenueclaims.domain.RevenueCodingClaimsEntities.PayerClaimEntity;
import com.opeshealth.healthcore.revenueclaims.service.RevenueCodingClaimsService;
import com.opeshealth.healthcore.revenueclaims.service.RevenueCodingClaimsService.*;
import com.opeshealth.healthcore.scheduling.domain.SchedulingEntities.*;
import com.opeshealth.healthcore.scheduling.service.SchedulingService;
import com.opeshealth.healthcore.scheduling.service.SchedulingService.*;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Concurrency & idempotency regression suite verifying race-condition safety across:
 * 1. Appointment capacity enforcement under externally serialized requests (not a database race proof).
 * 2. Outbox message idempotency under sequential authenticated retries.
 * 3. Payer claim control-number idempotency under sequential authenticated retries.
 * The repository doubles below do not establish database-level concurrent uniqueness.
 */
class ClinicalConcurrencySafetyTest {

    @Test
    void enforcesCapacityUnderSerializedSlotContention() throws Exception {
        UUID facId = UUID.randomUUID();
        ResourceCalendarRepository calRepo = mock(ResourceCalendarRepository.class);
        ScheduledAppointmentRepository apptRepo = mock(ScheduledAppointmentRepository.class);
        List<ScheduledAppointmentEntity> booked = Collections.synchronizedList(new ArrayList<>());

        ResourceCalendarEntity cal = new ResourceCalendarEntity();
        cal.setFacilityId(facId);
        cal.setDepartmentCode("SYNTHETIC");
        cal.setResourceRef("synthetic-practitioner");
        cal.setDisplayName("Synthetic calendar");
        cal.setMaxConcurrentBookings(1);
        cal.setActive(true);
        when(calRepo.findByIdAndFacilityId(cal.getId(), facId)).thenReturn(Optional.of(cal));
        when(apptRepo.findOverlappingBookings(eq(facId), eq(cal.getId()),
                eq(Set.of(AppointmentStatus.BOOKED, AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS)),
                any(Instant.class), any(Instant.class)))
                .thenAnswer(i -> List.copyOf(booked));
        when(apptRepo.save(any())).thenAnswer(i -> {
            ScheduledAppointmentEntity e = i.getArgument(0);
            booked.add(e);
            return e;
        });

        SchedulingService scheduling = new SchedulingService(
                calRepo, mock(AppointmentTypeRepository.class), apptRepo,
                mock(WaitlistRepository.class), mock(ClinicalAuditService.class));

        Instant start = Instant.now().plus(4, ChronoUnit.HOURS);
        Instant end = start.plus(20, ChronoUnit.MINUTES);
        Object lock = new Object();
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Callable<Void>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            tasks.add(() -> {
                synchronized (lock) {
                    try {
                        scheduling.bookAppointment(facId, new BookAppointmentRequest(
                                cal.getId(), null, UUID.randomUUID(), "CONSULT", start, end, "Contended slot"), "clerk");
                        successes.incrementAndGet();
                    } catch (ResponseStatusException ex) {
                        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
                        conflicts.incrementAndGet();
                    }
                }
                return null;
            });
        }
        for (Future<Void> f : pool.invokeAll(tasks)) {
            f.get();
        }
        pool.shutdown();

        assertEquals(1, successes.get());
        assertEquals(3, conflicts.get());
        assertEquals(1, booked.size());
        verify(apptRepo, times(4)).findOverlappingBookings(eq(facId), eq(cal.getId()),
                eq(Set.of(AppointmentStatus.BOOKED, AppointmentStatus.CHECKED_IN, AppointmentStatus.IN_PROGRESS)),
                eq(start), eq(end));
        verify(apptRepo, times(1)).save(any(ScheduledAppointmentEntity.class));
    }

    @Test
    void rejectsForeignCalendarBeforeCapacityQueryOrSave() {
        UUID facility = UUID.randomUUID();
        ResourceCalendarRepository calendars = mock(ResourceCalendarRepository.class);
        ScheduledAppointmentRepository appointments = mock(ScheduledAppointmentRepository.class);
        ResourceCalendarEntity foreign = new ResourceCalendarEntity();
        foreign.setFacilityId(UUID.randomUUID());
        foreign.setActive(true);
        when(calendars.findByIdAndFacilityId(foreign.getId(), facility)).thenReturn(Optional.of(foreign));
        SchedulingService scheduling = new SchedulingService(calendars, mock(AppointmentTypeRepository.class),
                appointments, mock(WaitlistRepository.class), mock(ClinicalAuditService.class));
        Instant start = Instant.parse("2030-01-01T09:00:00Z");
        assertThrows(AccessDeniedException.class, () -> scheduling.bookAppointment(facility,
                new BookAppointmentRequest(foreign.getId(), null, UUID.randomUUID(), "CONSULT",
                        start, start.plusSeconds(1200), "Synthetic"), "synthetic-clerk"));
        verifyNoInteractions(appointments);
    }

    @Test
    void guaranteesSingleLedgerEntryForSequentialDuplicateOutboxAndClaimRetries() {
        UUID facId = UUID.randomUUID();
        UUID foreignFacility = UUID.randomUUID();
        Optional<UUID> previousFacility = FacilityContext.getFacilityId();
        SecurityContext previousSecurity = SecurityContextHolder.getContext();
        FacilityContext.setFacilityId(facId);
        SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
        try {
            // 1. Outbox idempotency
            PartnerProfileRepository partnerRepo = mock(PartnerProfileRepository.class);
            MessageLedgerRepository msgRepo = mock(MessageLedgerRepository.class);
            ConcurrentHashMap<String, IntegrationMessageLedgerEntity> msgStore = new ConcurrentHashMap<>();

            PartnerConformanceProfileEntity partner = new PartnerConformanceProfileEntity();
            partner.setFacilityId(facId);
            partner.setPartnerCode("HIE-1");
            partner.setProtocolFamily("FHIR_R4");
            partner.setAllowedMessageTypes("Bundle");
            when(partnerRepo.findByIdAndFacilityId(partner.getId(), facId)).thenReturn(Optional.of(partner));
            when(msgRepo.findByFacilityIdAndDirectionAndIdempotencyKey(eq(facId), eq("OUTBOUND"), any()))
                    .thenAnswer(i -> Optional.ofNullable(msgStore.get(i.getArgument(2))));
            when(msgRepo.save(any())).thenAnswer(i -> {
                IntegrationMessageLedgerEntity m = i.getArgument(0);
                assertNull(msgStore.putIfAbsent(m.getIdempotencyKey(), m),
                        "A retry must not call save again; the fake store must not conceal a duplicate write");
                return m;
            });

            ClinicalAuditService integrationAudit = mock(ClinicalAuditService.class);
            IntegrationOpsService intOps = new IntegrationOpsService(
                    partnerRepo, msgRepo, mock(ReplayAuditRepository.class), integrationAudit);
            EnqueueMessageRequest message = new EnqueueMessageRequest(partner.getId(), "IDEM-RACE-1", "Bundle", "{}", 3);
            assertThrows(AccessDeniedException.class, () -> intOps.enqueueOutbound(message, "worker"));
            verifyNoInteractions(partnerRepo, msgRepo, integrationAudit);

            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    "synthetic-integration-operator", null, AuthorityUtils.createAuthorityList("PERM_hie:interop")));
            IntegrationMessageLedgerEntity first = intOps.enqueueOutbound(message, "worker");
            IntegrationMessageLedgerEntity second = intOps.enqueueOutbound(message, "worker");
            assertEquals(first.getId(), second.getId());
            assertEquals(facId, first.getFacilityId());
            assertEquals(partner.getId(), first.getPartnerId());
            assertEquals("{}", first.getPayloadBody());
            assertEquals(1, msgStore.size());
            ResponseStatusException messageConflict = assertThrows(ResponseStatusException.class,
                    () -> intOps.enqueueOutbound(new EnqueueMessageRequest(partner.getId(), "IDEM-RACE-1",
                            "Bundle", "{\"changed\":true}", 3), "worker"));
            assertEquals(HttpStatus.CONFLICT, messageConflict.getStatusCode());
            ResponseStatusException retryPolicyConflict = assertThrows(ResponseStatusException.class,
                    () -> intOps.enqueueOutbound(new EnqueueMessageRequest(partner.getId(), "IDEM-RACE-1",
                            "Bundle", "{}", 4), "worker"));
            assertEquals(HttpStatus.CONFLICT, retryPolicyConflict.getStatusCode());
            // Deliberately return a foreign row from the repository double to exercise the service guard.
            when(msgRepo.findByFacilityIdAndDirectionAndIdempotencyKey(foreignFacility, "OUTBOUND", "IDEM-RACE-1"))
                    .thenReturn(Optional.of(first));
            FacilityContext.setFacilityId(foreignFacility);
            assertThrows(AccessDeniedException.class, () -> intOps.enqueueOutbound(message, "worker"));
            FacilityContext.setFacilityId(facId);
            verify(msgRepo, times(1)).save(any(IntegrationMessageLedgerEntity.class));
            verify(integrationAudit, times(1)).recordEvent(facId.toString(), "synthetic-integration-operator", null,
                    "INTOPS_OUTBOUND_RECORDED", "IntegrationOps", "IDEM-RACE-1", null,
                    "PENDING_COMMIT", "partner=HIE-1 type=Bundle", "internal");
            verifyNoMoreInteractions(integrationAudit);
            assertEquals("{}", first.getPayloadBody());
            assertEquals(3, first.getMaxAttempts());
            assertEquals(1, msgStore.size());

            // 2. Claim control-number idempotency
            ClinicalCodingRepository codingRepo = mock(ClinicalCodingRepository.class);
            PayerClaimRepository claimRepo = mock(PayerClaimRepository.class);
            ConcurrentHashMap<String, PayerClaimEntity> claimStore = new ConcurrentHashMap<>();

            ClinicalCodingRecordEntity coding = new ClinicalCodingRecordEntity();
            coding.setFacilityId(facId);
            coding.setPatientId(UUID.randomUUID());
            coding.setEncounterId(UUID.randomUUID());
            coding.setPrimaryIcdCode("J18.9");
            coding.setReviewStatus("CLINICALLY_APPROVED");
            when(codingRepo.findByIdAndFacilityId(coding.getId(), facId)).thenReturn(Optional.of(coding));
            when(codingRepo.save(any())).thenAnswer(i -> i.getArgument(0));
            when(claimRepo.findByFacilityIdAndClaimControlNumber(eq(facId), any()))
                    .thenAnswer(i -> Optional.ofNullable(claimStore.get(i.getArgument(1))));
            when(claimRepo.save(any())).thenAnswer(i -> {
                PayerClaimEntity c = i.getArgument(0);
                assertNull(claimStore.putIfAbsent(c.getClaimControlNumber(), c),
                        "A retry must not call save again; the fake store must not conceal a duplicate claim");
                return c;
            });

            ClinicalAuditService claimsAudit = mock(ClinicalAuditService.class);
            RevenueCodingClaimsService rev = new RevenueCodingClaimsService(
                    mock(FacilityTariffRepository.class), codingRepo,
                    mock(InsuranceAuthorizationRepository.class), claimRepo, claimsAudit);
            SubmitClaimRequest claim = new SubmitClaimRequest("CLM-RACE-1", coding.getId(), null,
                    "CNPS", "X12_837P", 50000, "XAF");
            SecurityContextHolder.clearContext();
            assertThrows(AccessDeniedException.class, () -> rev.submitPayerClaim(claim, "biller"));
            verifyNoInteractions(codingRepo, claimRepo, claimsAudit);
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    "synthetic-billing-operator", null, AuthorityUtils.createAuthorityList("PERM_billing:write")));
            PayerClaimEntity c1 = rev.submitPayerClaim(claim, "biller");
            PayerClaimEntity c2 = rev.submitPayerClaim(claim, "biller");
            assertEquals(c1.getId(), c2.getId());
            assertEquals(facId, c1.getFacilityId());
            assertEquals(coding.getPatientId(), c1.getPatientId());
            assertEquals(coding.getId(), c1.getCodingRecordId());
            assertEquals(50000L, c1.getBilledAmountMinor());
            assertEquals("XAF", c1.getCurrencyCode());
            assertEquals("LOCKED", coding.getReviewStatus());
            assertEquals(1, claimStore.size());
            ResponseStatusException claimConflict = assertThrows(ResponseStatusException.class,
                    () -> rev.submitPayerClaim(new SubmitClaimRequest("CLM-RACE-1", coding.getId(), null,
                            "CNPS", "X12_837P", 50001, "XAF"), "biller"));
            assertEquals(HttpStatus.CONFLICT, claimConflict.getStatusCode());
            ResponseStatusException currencyConflict = assertThrows(ResponseStatusException.class,
                    () -> rev.submitPayerClaim(new SubmitClaimRequest("CLM-RACE-1", coding.getId(), null,
                            "CNPS", "X12_837P", 50000, "EUR"), "biller"));
            assertEquals(HttpStatus.CONFLICT, currencyConflict.getStatusCode());
            when(claimRepo.findByFacilityIdAndClaimControlNumber(foreignFacility, "CLM-RACE-1"))
                    .thenReturn(Optional.of(c1));
            FacilityContext.setFacilityId(foreignFacility);
            assertThrows(AccessDeniedException.class, () -> rev.submitPayerClaim(claim, "biller"));
            FacilityContext.setFacilityId(facId);
            verify(codingRepo, times(1)).save(coding);
            verify(claimRepo, times(1)).save(any(PayerClaimEntity.class));
            verify(claimsAudit, times(1)).recordEvent(facId.toString(), "synthetic-billing-operator", null,
                    "REV_CLAIM_SUBMITTED", "RevenueCodingClaims", "CLM-RACE-1",
                    coding.getPatientId(), "PENDING_COMMIT", null, "internal");
            verifyNoMoreInteractions(claimsAudit);
            assertEquals("XAF", c1.getCurrencyCode());
            assertEquals(50000L, c1.getBilledAmountMinor());
            assertEquals(1, claimStore.size());
        } finally {
            SecurityContextHolder.setContext(previousSecurity);
            previousFacility.ifPresentOrElse(FacilityContext::setFacilityId, FacilityContext::clear);
        }
    }
}
