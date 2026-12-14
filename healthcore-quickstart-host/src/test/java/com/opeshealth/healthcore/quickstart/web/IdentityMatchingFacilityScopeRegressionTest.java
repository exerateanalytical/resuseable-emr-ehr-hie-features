package com.opeshealth.healthcore.quickstart.web;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.quickstart.service.IdentityMatchingService;
import com.opeshealth.healthcore.service.PatientService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.security.tenant.FacilityTenantInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IdentityMatchingFacilityScopeRegressionTest {
    private static final UUID A = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-000000000002");

    @AfterEach
    void clearContext() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void missingScopeFailsClosedEvenWithSuppliedFacility() {
        denied(null, null);
        denied(A, null);
        denied(null, A);
        denied(A, A);
    }

    @Test
    void matchingAssertionsUseOnlyVerifiedFacility() throws Exception {
        authenticate();
        var req = new MockHttpServletRequest("POST", "/api/v1/identity-matching/$match");
        var res = new MockHttpServletResponse();
        var invoked = new java.util.concurrent.atomic.AtomicBoolean();
        new FacilityTenantInterceptor().doFilter(req, res, (request, response) -> {
            invoked.set(true);
            assertEquals(A, IdentityMatchingController.requireMatchFacility(null, null));
            assertEquals(A, IdentityMatchingController.requireMatchFacility(A, null));
            assertEquals(A, IdentityMatchingController.requireMatchFacility(null, A));
            assertEquals(A, IdentityMatchingController.requireMatchFacility(A, A));
            denied(B, A);
            denied(A, B);
            denied(B, B);
        });
        assertTrue(invoked.get());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test
    void forgedFacilityHeaderNeverReachesMatchScope() throws Exception {
        authenticate();
        var req = new MockHttpServletRequest("POST", "/api/v1/fhir/Patient/$match");
        req.addHeader(FacilityTenantInterceptor.HEADER_FACILITY_ID, B.toString());
        var res = new MockHttpServletResponse();
        new FacilityTenantInterceptor().doFilter(req, res, (request, response) ->
                fail("Unauthorised request reached the matching controller"));
        assertEquals(403, res.getStatus());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test
    void rejectedBodyScopeClearsThreadContext() {
        authenticate();
        var req = new MockHttpServletRequest("POST", "/api/v1/identity-matching/$match");
        var res = new MockHttpServletResponse();
        var error = assertThrows(ResponseStatusException.class, () ->
                new FacilityTenantInterceptor().doFilter(req, res, (request, response) ->
                        IdentityMatchingController.requireMatchFacility(B, null)));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        assertTrue(FacilityContext.getFacilityId().isEmpty());
    }

    @Test
    void pairwiseComparisonWithoutFacilityCannotReadOrScore() {
        var repo = mock(PatientRepository.class);
        var patients = new PatientService(repo);
        var matcher = mock(IdentityMatchingService.class);
        var controller = new IdentityMatchingController(matcher, patients);
        var error = assertThrows(ResponseStatusException.class,
                () -> controller.compareTwoPatients(A, B));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> patients.getPatientByIdInFacility(A, A));
        verifyNoInteractions(repo, matcher);
    }

    @Test
    void pairwiseComparisonOnlyReadsBothPatientsWithinFacility() {
        FacilityContext.setFacilityId(A);
        var repo = mock(PatientRepository.class);
        var patients = new PatientService(repo);
        var matcher = spy(new IdentityMatchingService(patients));
        var controller = new IdentityMatchingController(matcher, patients);
        var left = syntheticPatient(UUID.randomUUID(), A);
        var right = syntheticPatient(UUID.randomUUID(), A);
        when(repo.findByIdAndFacilityId(left.getId(), A)).thenReturn(Optional.of(left));
        when(repo.findByIdAndFacilityId(right.getId(), A)).thenReturn(Optional.of(right));

        assertNotNull(controller.compareTwoPatients(left.getId(), right.getId()).getBody());
        verify(repo).findByIdAndFacilityId(left.getId(), A);
        verify(repo).findByIdAndFacilityId(right.getId(), A);
        verify(matcher).computeProbabilisticScore(left, right);
        verifyNoMoreInteractions(repo);
    }

    @Test
    void pairwiseComparisonRejectsForeignOrMissingRecordWithoutScoring() {
        FacilityContext.setFacilityId(A);
        var repo = mock(PatientRepository.class);
        var patients = new PatientService(repo);
        var matcher = mock(IdentityMatchingService.class);
        var controller = new IdentityMatchingController(matcher, patients);
        var local = syntheticPatient(UUID.randomUUID(), A);
        var foreign = syntheticPatient(UUID.randomUUID(), B);
        when(repo.findByIdAndFacilityId(local.getId(), A)).thenReturn(Optional.of(local));
        when(repo.findByIdAndFacilityId(foreign.getId(), A)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class,
                () -> controller.compareTwoPatients(local.getId(), foreign.getId()));
        assertThrows(NoSuchElementException.class,
                () -> controller.compareTwoPatients(foreign.getId(), local.getId()));
        // Even an incorrectly implemented repository must not expose a foreign record.
        when(repo.findByIdAndFacilityId(foreign.getId(), A)).thenReturn(Optional.of(foreign));
        assertThrows(NoSuchElementException.class,
                () -> controller.compareTwoPatients(local.getId(), foreign.getId()));
        assertThrows(org.springframework.security.access.AccessDeniedException.class,
                () -> patients.getPatientByIdInFacility(foreign.getId(), B));
        verify(repo, times(2)).findByIdAndFacilityId(local.getId(), A);
        verify(repo, times(3)).findByIdAndFacilityId(foreign.getId(), A);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(matcher);
    }

    @Test
    void pairwiseComparisonCannotFollowMergePointerOutsideFacility() {
        FacilityContext.setFacilityId(A);
        var repo = mock(PatientRepository.class);
        var patients = new PatientService(repo);
        var matcher = mock(IdentityMatchingService.class);
        var controller = new IdentityMatchingController(matcher, patients);
        var alias = syntheticPatient(UUID.randomUUID(), A);
        var foreign = syntheticPatient(UUID.randomUUID(), B);
        alias.setGoldenRecord(false);
        alias.setActive(false); // Persisted merge sources are inactive.
        alias.setSurvivingPatientId(foreign.getId());
        when(repo.findByIdAndFacilityId(alias.getId(), A)).thenReturn(Optional.of(alias));
        when(repo.findByIdAndFacilityId(foreign.getId(), A)).thenReturn(Optional.empty());

        assertThrows(NoSuchElementException.class,
                () -> controller.compareTwoPatients(alias.getId(), UUID.randomUUID()));
        verify(repo).findByIdAndFacilityId(alias.getId(), A);
        verify(repo).findByIdAndFacilityId(foreign.getId(), A);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(matcher);
    }

    @Test
    void pairwiseComparisonRejectsMalformedActiveAliasBeforeScoringOrSurvivorLookup() {
        FacilityContext.setFacilityId(A);
        var repo = mock(PatientRepository.class);
        var patients = new PatientService(repo);
        var matcher = mock(IdentityMatchingService.class);
        var controller = new IdentityMatchingController(matcher, patients);
        var alias = syntheticPatient(UUID.randomUUID(), A);
        var survivor = syntheticPatient(UUID.randomUUID(), A);
        alias.setGoldenRecord(false);
        alias.setSurvivingPatientId(survivor.getId());
        assertTrue(alias.isActive());
        when(repo.findByIdAndFacilityId(alias.getId(), A)).thenReturn(Optional.of(alias));

        assertThrows(NoSuchElementException.class,
                () -> controller.compareTwoPatients(alias.getId(), UUID.randomUUID()));
        assertTrue(alias.isActive());
        assertEquals(survivor.getId(), alias.getSurvivingPatientId());
        verify(repo).findByIdAndFacilityId(alias.getId(), A);
        verifyNoMoreInteractions(repo);
        verifyNoInteractions(matcher);
    }

    private static PatientAggregateEntity syntheticPatient(UUID id, UUID facility) {
        var patient = new PatientAggregateEntity();
        patient.setId(id);
        patient.setFacilityId(facility);
        patient.setGoldenRecord(true);
        patient.setActive(true);
        patient.setFamilyName("Synthetic");
        patient.setGivenName("Patient");
        return patient;
    }

    private static void denied(UUID body, UUID header) {
        var error = assertThrows(ResponseStatusException.class, () ->
                IdentityMatchingController.requireMatchFacility(body, header));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
    }

    private static void authenticate() {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("synthetic-test-token")
                .header("alg", "RS256")
                .subject("synthetic-practitioner")
                .claim("facility_id", A.toString())
                .issuedAt(now.minusSeconds(10))
                .expiresAt(now.plusSeconds(60))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
    }
}
