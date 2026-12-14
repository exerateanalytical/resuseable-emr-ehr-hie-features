package com.opeshealth.healthcore.revenueclaims;

import com.opeshealth.healthcore.revenueclaims.domain.RevenueCodingClaimsEntities.*;
import com.opeshealth.healthcore.revenueclaims.service.RevenueCodingClaimsService;
import com.opeshealth.healthcore.revenueclaims.service.RevenueCodingClaimsService.*;
import com.opeshealth.healthcore.security.audit.ClinicalAuditService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RevenueCodingClaimsServiceTest {

    private FacilityTariffRepository tariffRepo;
    private ClinicalCodingRepository codingRepo;
    private InsuranceAuthorizationRepository authRepo;
    private PayerClaimRepository claimRepo;
    private RevenueCodingClaimsService service;
    private ClinicalAuditService auditService;
    private UUID facilityId;

    @BeforeEach
    void setUp() {
        tariffRepo = mock(FacilityTariffRepository.class);
        codingRepo = mock(ClinicalCodingRepository.class);
        authRepo = mock(InsuranceAuthorizationRepository.class);
        claimRepo = mock(PayerClaimRepository.class);
        when(tariffRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(codingRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(authRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(claimRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        auditService = mock(ClinicalAuditService.class);
        service = new RevenueCodingClaimsService(tariffRepo, codingRepo, authRepo, claimRepo, auditService);
        authenticate("coder.1");
        facilityId = UUID.randomUUID();
        FacilityContext.setFacilityId(facilityId);
    }

    @AfterEach
    void tearDown() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    private void authenticate(String name) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(name, null, List.of()));
    }

    @Test
    void enforcesHumanClinicalReviewSeparationAndPriorAuthBeforeClaimSubmission() {
        UUID patientId = UUID.randomUUID();
        UUID encounterId = UUID.randomUUID();

        // Reject invalid ICD-10 syntax
        assertThrows(IllegalArgumentException.class, () -> service.createCodingAssignment(
                new CreateCodingRequest(patientId, encounterId, "ICD10", "BADCODE", null, "99213", "DRG-101", "coder.1", 50000)));

        ClinicalCodingRecordEntity coding = service.createCodingAssignment(
                new CreateCodingRequest(patientId, encounterId, "ICD10", "J18.9", "I10", "99223", "DRG-194", "coder.1", 75000));
        assertEquals("PENDING_CLINICAL_REVIEW", coding.getReviewStatus());
        when(codingRepo.findByIdAndFacilityId(coding.getId(), facilityId)).thenReturn(Optional.of(coding));

        // Self-review blocked
        assertThrows(ResponseStatusException.class, () -> service.approveClinicalCoding(coding.getId(), "coder.1"));

        // Claim blocked prior to approval
        assertThrows(ResponseStatusException.class, () -> service.submitPayerClaim(
                new SubmitClaimRequest("CLM-1001", coding.getId(), null, "CNPS", "X12_837P", 75000, "XAF"), "biller.1"));

        // Independent reviewer approves coding
        assertThrows(AccessDeniedException.class, () -> service.approveClinicalCoding(coding.getId(), "dr.reviewer"));
        authenticate("dr.reviewer");
        service.approveClinicalCoding(coding.getId(), "dr.reviewer");
        assertThrows(ResponseStatusException.class, () -> service.approveClinicalCoding(coding.getId(), "dr.reviewer"));
        assertEquals("CLINICALLY_APPROVED", coding.getReviewStatus());

        // Prior auth workflow
        InsuranceAuthorizationEntity auth = service.verifyEligibilityAndRequestAuth(
                new EligibilityAuthRequest(patientId, "CNPS", "POL-8899", "99223", true, 1), "biller.1");
        when(authRepo.findByIdAndFacilityId(auth.getId(), facilityId)).thenReturn(Optional.of(auth));

        // Pending auth blocks claim submission
        assertThrows(ResponseStatusException.class, () -> service.submitPayerClaim(
                new SubmitClaimRequest("CLM-1001", coding.getId(), auth.getId(), "CNPS", "X12_837P", 75000, "XAF"), "biller.1"));

        service.decidePriorAuth(auth.getId(), true, 1, LocalDate.now().plusDays(30), "payer.desk");
        PayerClaimEntity claim = service.submitPayerClaim(
                new SubmitClaimRequest("CLM-1001", coding.getId(), auth.getId(), "CNPS", "X12_837P", 75000, "XAF"), "biller.1");
        assertEquals("SUBMITTED", claim.getClaimStatus());
        assertEquals("LOCKED", coding.getReviewStatus());
        verify(auditService).recordEvent(facilityId.toString(), "dr.reviewer", null, "REV_CODING_APPROVED",
                "RevenueCodingClaims", coding.getId().toString(), patientId, "PENDING_COMMIT", null, "internal");
        when(claimRepo.findByFacilityIdAndClaimControlNumber(facilityId, "CLM-1001")).thenReturn(Optional.of(claim));
        assertSame(claim, service.submitPayerClaim(new SubmitClaimRequest("CLM-1001", coding.getId(), auth.getId(),
                "CNPS", "X12_837P", 75000, "XAF"), "biller.1"));
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.submitPayerClaim(
                new SubmitClaimRequest("CLM-1001", coding.getId(), auth.getId(), "CNPS", "X12_837P", 76000, "XAF"), "biller.1")).getStatusCode().value());
    }

    @Test
    void reconcilesEraRemittanceDenialAppealAndRefundCap() {
        PayerClaimEntity claim = new PayerClaimEntity();
        claim.setFacilityId(facilityId);
        claim.setClaimControlNumber("CLM-2002");
        claim.setPatientId(UUID.randomUUID());
        claim.setEncounterId(UUID.randomUUID());
        claim.setCodingRecordId(UUID.randomUUID());
        claim.setPayerCode("ALLIANZ");
        claim.setBilledAmountMinor(100000);
        when(claimRepo.findByIdAndFacilityId(claim.getId(), facilityId)).thenReturn(Optional.of(claim));

        // Paid > allowed rejected
        assertThrows(IllegalArgumentException.class, () -> service.postEraRemittance(
                claim.getId(), new PostEraRemittanceRequest("ERA-1", 80000, 90000, 0, null), "era.bot"));

        // Denial -> Appeal
        service.postEraRemittance(claim.getId(), new PostEraRemittanceRequest("ERA-2", 0, 0, 0, "CO-197"), "era.bot");
        assertEquals("DENIED", claim.getClaimStatus());
        service.appealDeniedClaim(claim.getId(), "Attached signed operative note and approved PA", "biller.1");
        assertEquals("APPEALED", claim.getClaimStatus());

        // Paid via ERA -> Refund capped at paid amount
        service.postEraRemittance(claim.getId(), new PostEraRemittanceRequest("ERA-3", 95000, 85000, 10000, null), "era.bot");
        assertEquals("PAID", claim.getClaimStatus());
        assertThrows(ResponseStatusException.class, () -> service.recordClaimRefund(claim.getId(), 90000, "Over-refund", "biller.1"));
        service.recordClaimRefund(claim.getId(), 85000, "Duplicate payer wire reversal", "biller.1");
        assertEquals("REFUNDED", claim.getClaimStatus());
        assertThrows(ResponseStatusException.class, () -> service.postEraRemittance(
                claim.getId(), new PostEraRemittanceRequest("ERA-4", 10, 10, 0, null), "era.bot"));
        assertEquals(85000, claim.getPaidAmountMinor());
    }

    @Test
    void rejectsForeignClaimAndUnauthenticatedMutationBeforeSave() {
        PayerClaimEntity claim = new PayerClaimEntity();
        claim.setFacilityId(UUID.randomUUID());
        claim.setPatientId(UUID.randomUUID());
        claim.setEncounterId(UUID.randomUUID());
        claim.setCodingRecordId(UUID.randomUUID());
        when(claimRepo.findByIdAndFacilityId(claim.getId(), facilityId)).thenReturn(Optional.of(claim));
        assertThrows(AccessDeniedException.class, () -> service.recordClaimRefund(claim.getId(), 1, "test", "spoofed"));
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class, () -> service.recordClaimRefund(claim.getId(), 1, "test", "spoofed"));
        verify(claimRepo, never()).save(any());
        verifyNoInteractions(auditService);
    }

    @Test
    void rejectsAuthorizationForDifferentPatientOrPayerBeforeLockingCoding() {
        ClinicalCodingRecordEntity coding = new ClinicalCodingRecordEntity();
        coding.setFacilityId(facilityId);
        coding.setPatientId(UUID.randomUUID());
        coding.setEncounterId(UUID.randomUUID());
        coding.setReviewStatus("CLINICALLY_APPROVED");
        InsuranceAuthorizationEntity auth = new InsuranceAuthorizationEntity();
        auth.setFacilityId(facilityId);
        auth.setPatientId(UUID.randomUUID());
        auth.setPayerCode("CNPS");
        auth.setAuthStatus("APPROVED");
        when(codingRepo.findByIdAndFacilityId(coding.getId(), facilityId)).thenReturn(Optional.of(coding));
        when(authRepo.findByIdAndFacilityId(auth.getId(), facilityId)).thenReturn(Optional.of(auth));
        SubmitClaimRequest request = new SubmitClaimRequest("TEST-1", coding.getId(), auth.getId(),
                "CNPS", "FHIR_CLAIM", 100, "XAF");
        assertThrows(AccessDeniedException.class, () -> service.submitPayerClaim(request, "test"));
        auth.setPatientId(coding.getPatientId());
        auth.setPayerCode("OTHER");
        assertThrows(AccessDeniedException.class, () -> service.submitPayerClaim(request, "test"));
        assertEquals("CLINICALLY_APPROVED", coding.getReviewStatus());
        verify(codingRepo, never()).save(any());
        verify(claimRepo, never()).save(any());
    }

    @Test
    void rejectsOverflowingRefundAndUnbalancedRemittance() {
        PayerClaimEntity claim = new PayerClaimEntity();
        claim.setFacilityId(facilityId);
        claim.setPatientId(UUID.randomUUID());
        claim.setEncounterId(UUID.randomUUID());
        claim.setCodingRecordId(UUID.randomUUID());
        claim.setPaidAmountMinor(Long.MAX_VALUE);
        claim.setRefundAmountMinor(Long.MAX_VALUE - 1);
        when(claimRepo.findByIdAndFacilityId(claim.getId(), facilityId)).thenReturn(Optional.of(claim));
        assertThrows(ResponseStatusException.class, () -> service.recordClaimRefund(claim.getId(), 2, "test", "test"));
        assertThrows(IllegalArgumentException.class, () -> service.postEraRemittance(claim.getId(),
                new PostEraRemittanceRequest("TEST-ERA", Long.MAX_VALUE, Long.MAX_VALUE, 1, null), "test"));
        assertEquals(Long.MAX_VALUE - 1, claim.getRefundAmountMinor());
        verify(claimRepo, never()).save(any());
    }
}
