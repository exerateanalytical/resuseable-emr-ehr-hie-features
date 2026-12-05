package com.opeshealth.healthcore.portal;

import com.opeshealth.healthcore.orders.domain.OrdersResultsEntities.*;
import com.opeshealth.healthcore.orders.service.UnifiedOrdersResultsService;
import com.opeshealth.healthcore.portal.domain.PatientPortalEntities.*;
import com.opeshealth.healthcore.portal.service.PatientPortalService;
import com.opeshealth.healthcore.portal.service.PatientPortalService.*;
import com.opeshealth.healthcore.scheduling.service.SchedulingService;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PatientPortalServiceTest {

    private PortalAccountRepository accountRepo;
    private ProxyGrantRepository proxyRepo;
    private MessageThreadRepository threadRepo;
    private PortalMessageRepository messageRepo;
    private SchedulingService schedulingService;
    private UnifiedOrdersResultsService ordersResultsService;
    private PatientPortalService service;

    @BeforeEach
    void setUp() {
        accountRepo = mock(PortalAccountRepository.class);
        proxyRepo = mock(ProxyGrantRepository.class);
        threadRepo = mock(MessageThreadRepository.class);
        messageRepo = mock(PortalMessageRepository.class);
        schedulingService = mock(SchedulingService.class);
        ordersResultsService = mock(UnifiedOrdersResultsService.class);
        when(accountRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(proxyRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(threadRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(messageRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new PatientPortalService(accountRepo, proxyRepo, threadRepo, messageRepo,
                schedulingService, ordersResultsService, mock(ClinicalAuditService.class));
    }

    @Test
    void enforcesOwnershipAndOnlyReleasesFinalResults() {
        UUID facId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        PatientPortalAccountEntity acct = service.enrollAccount(facId, new EnrollPortalAccountRequest(
                patientId, "sub-patient-1", "en", "p@example.org", "+237600000001"));
        when(accountRepo.findByFacilityIdAndIdentitySubjectAndActiveTrue(facId, "sub-patient-1"))
                .thenReturn(Optional.of(acct));
        when(proxyRepo.findByFacilityIdAndPatientIdAndProxySubjectAndRevokedFalse(eq(facId), eq(patientId), any()))
                .thenReturn(List.of());

        // Unauthorized caller blocked
        assertThrows(AccessDeniedException.class, () -> service.getReleasedResults(facId, "intruder", patientId));

        // Only FINAL / AMENDED results returned; PRELIMINARY hidden
        ClinicalResultEntity prelim = new ClinicalResultEntity();
        prelim.setFacilityId(facId);
        prelim.setPatientId(patientId);
        prelim.setStatus(ResultStatus.PRELIMINARY);
        prelim.setResultCode("2823-3");
        prelim.setResultDisplay("Potassium");
        ClinicalResultEntity fin = new ClinicalResultEntity();
        fin.setFacilityId(facId);
        fin.setPatientId(patientId);
        fin.setStatus(ResultStatus.FINAL);
        fin.setResultCode("2345-7");
        fin.setResultDisplay("Glucose");
        fin.setNumericValue(new BigDecimal("5.1"));
        fin.setAbnormalFlag(AbnormalFlag.NORMAL);
        when(ordersResultsService.listPatientResults(facId, patientId)).thenReturn(List.of(prelim, fin));

        List<PortalReleasedResultView> released = service.getReleasedResults(facId, "sub-patient-1", patientId);
        assertEquals(1, released.size());
        assertEquals("2345-7", released.get(0).resultCode());

        // Scoped proxy grant succeeds for patient
        PatientProxyGrantEntity grant = service.grantProxyAccess(facId, "sub-patient-1", false,
                new GrantProxyRequest(patientId, "sub-parent", "MOTHER",
                        Set.of(PortalScope.RESULTS), Instant.now().plus(30, ChronoUnit.DAYS)));
        assertFalse(grant.isRevoked());
        assertEquals("RESULTS", grant.getAllowedScopesCsv());
        when(proxyRepo.findByFacilityIdAndPatientIdAndProxySubjectAndRevokedFalse(facId, patientId, "sub-parent"))
                .thenReturn(List.of(grant));
        assertEquals("PROXY", service.assertPortalAccess(facId, "sub-parent", patientId, PortalScope.RESULTS));
        assertThrows(AccessDeniedException.class,
                () -> service.assertPortalAccess(facId, "sub-parent", patientId, PortalScope.CONSENT));
    }

    @Test
    void rejectsMismatchedOrInactiveSelfAccount() {
        UUID facility = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        PatientPortalAccountEntity row = new PatientPortalAccountEntity();
        row.setPatientId(patient);
        row.setIdentitySubject("subject");
        row.setFacilityId(UUID.randomUUID());
        when(accountRepo.findByFacilityIdAndIdentitySubjectAndActiveTrue(facility, "subject"))
                .thenReturn(Optional.of(row));
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "subject", patient));
        row.setFacilityId(facility);
        row.setIdentitySubject("other");
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "subject", patient));
        row.setIdentitySubject("subject");
        row.setActive(false);
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "subject", patient));
        verifyNoInteractions(ordersResultsService);
        verifyNoInteractions(proxyRepo);
    }

    @Test
    void rejectsForeignRevokedExpiredAndMalformedProxyGrants() {
        UUID facility = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        PatientProxyGrantEntity grant = new PatientProxyGrantEntity();
        grant.setFacilityId(facility);
        grant.setPatientId(patient);
        grant.setProxySubject("proxy");
        grant.setAllowedScopesCsv("RESULTS");
        grant.setExpiresAt(Instant.now().plus(1, ChronoUnit.DAYS));
        when(proxyRepo.findByFacilityIdAndPatientIdAndProxySubjectAndRevokedFalse(facility, patient, "proxy"))
                .thenReturn(List.of(grant));
        assertEquals("PROXY", service.assertPortalAccess(facility, "proxy", patient, PortalScope.RESULTS));
        grant.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "proxy", patient));
        grant.setFacilityId(facility);
        grant.setPatientId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "proxy", patient));
        grant.setPatientId(patient);
        grant.setProxySubject("other");
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "proxy", patient));
        grant.setProxySubject("proxy");
        grant.setRevoked(true);
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "proxy", patient));
        grant.setRevoked(false);
        grant.setExpiresAt(Instant.now().minus(1, ChronoUnit.DAYS));
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "proxy", patient));
        grant.setExpiresAt(null);
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "proxy", patient));
        verifyNoInteractions(ordersResultsService);
    }

    @Test
    void rejectsCrossFacilityAndCrossPatientResultsEvenWhenCallerIsAuthorized() {
        UUID facility = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        PatientPortalAccountEntity account = new PatientPortalAccountEntity();
        account.setFacilityId(facility);
        account.setPatientId(patient);
        account.setIdentitySubject("subject");
        when(accountRepo.findByFacilityIdAndIdentitySubjectAndActiveTrue(facility, "subject"))
                .thenReturn(Optional.of(account));
        ClinicalResultEntity result = new ClinicalResultEntity();
        result.setStatus(ResultStatus.FINAL);
        result.setFacilityId(UUID.randomUUID());
        result.setPatientId(patient);
        when(ordersResultsService.listPatientResults(facility, patient)).thenReturn(List.of(result));
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "subject", patient));
        result.setFacilityId(facility);
        result.setPatientId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "subject", patient));
        result.setPatientId(patient);
        result.setFacilityId(null);
        assertThrows(AccessDeniedException.class,
                () -> service.getReleasedResults(facility, "subject", patient));
    }
}
