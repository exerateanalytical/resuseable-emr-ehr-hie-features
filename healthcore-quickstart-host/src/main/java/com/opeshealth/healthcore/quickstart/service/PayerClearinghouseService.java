/*
 * Copyright (c) 2026 Opes Health Systems (https://www.opeshealthsystems.com)
 *
 * Author: Jude Nshome — Opes Health Systems
 * Email: nshome@opesware.com
 * Organization: Opes Health Systems, Douala, Cameroon
 *
 * Licensed under the Opes HealthCore Enterprise SDK License.
 */
package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.audit.ClinicalAudit;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Payer clearinghouse API contract. The reference host has no authenticated payer
 * transport or durable claim and remittance store. Until those are available it
 * must not manufacture submission, adjudication, appeal or history evidence.
 */
@Service
public class PayerClearinghouseService {

    public record ClaimSubmissionRequest(
            UUID facilityId,
            UUID patientId,
            String payerId,
            String memberPolicyNumber,
            String claimType,
            String renderingProviderNpi,
            LocalDate serviceDate,
            List<String> icd10DiagnosisCodes,
            List<ClaimServiceLine> serviceLines,
            String currencyCode
    ) {}

    public record ClaimServiceLine(
            String cptOrProcedureCode,
            String description,
            int units,
            long unitChargeMinorUnits
    ) {}

    public record ScrubbingValidationResult(
            boolean passed,
            List<String> errors,
            List<String> warnings
    ) {}

    public record ClearinghouseClaimRecord(
            UUID claimId,
            UUID facilityId,
            UUID patientId,
            String payerId,
            String memberPolicyNumber,
            String claimType,
            long totalBilledMinorUnits,
            long totalPaidMinorUnits,
            long patientResponsibilityMinorUnits,
            String currencyCode,
            String status,
            String ediX12837Payload,
            ScrubbingValidationResult scrubbingResult,
            String denialCarcCode,
            String denialReasonText,
            String fhirExplanationOfBenefitJson,
            Instant submittedAt,
            Instant adjudicatedAt
    ) {}

    public record Edi835RemittanceRequest(
            UUID claimId,
            String payerTraceNumber,
            long paidAmountMinorUnits,
            long patientResponsibilityMinorUnits,
            String carcAdjustmentCode,
            String rarcRemarkCode,
            String adjudicationStatus
    ) {}

    public record ClaimAppealRequest(
            String appealedByUserId,
            String clinicalJustificationText,
            List<String> supportingAttachmentRefs
    ) {}

    // Retain the existing constructor contract for host wiring and callers.
    @Autowired
    public PayerClearinghouseService(@Autowired(required = false) FhirAuditLoggingService fhirAuditLoggingService) {
        // No synthetic audit events: the existing audit aspect remains responsible for attempts.
    }

    public PayerClearinghouseService() {
        this(null);
    }

    private static void requireFacility(UUID requested) {
        UUID active = FacilityContext.getFacilityId().orElseThrow(() ->
                new AccessDeniedException("Active facility context required for clearinghouse operations"));
        if (requested != null && !active.equals(requested)) {
            throw new AccessDeniedException("Requested facility does not match active facility context");
        }
    }

    private static ResponseStatusException authorityUnavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Authoritative clearinghouse evidence unavailable; no claim or financial decision was recorded");
    }

    @ClinicalAudit(action = "CLEARINGHOUSE_CLAIM_SUBMIT", resourceType = "Claim")
    public ClearinghouseClaimRecord scrubAndSubmitClaim(ClaimSubmissionRequest request) {
        requireFacility(request == null ? null : request.facilityId());
        if (request == null || request.patientId() == null) {
            throw new IllegalArgumentException("ClaimSubmissionRequest with patientId is required");
        }
        throw authorityUnavailable();
    }

    @ClinicalAudit(action = "CLEARINGHOUSE_EDI_835_RECONCILE", resourceType = "ExplanationOfBenefit")
    public ClearinghouseClaimRecord reconcileEdi835Remittance(Edi835RemittanceRequest remittance) {
        requireFacility(null);
        if (remittance == null || remittance.claimId() == null) {
            throw new IllegalArgumentException("Edi835RemittanceRequest with claimId is required");
        }
        // Caller-supplied amounts and status are not authenticated settlement evidence.
        throw authorityUnavailable();
    }

    @ClinicalAudit(action = "CLEARINGHOUSE_CLAIM_APPEAL", resourceType = "Claim")
    public ClearinghouseClaimRecord fileDenialAppeal(UUID claimId, ClaimAppealRequest appealRequest) {
        requireFacility(null);
        if (claimId == null || appealRequest == null || appealRequest.clinicalJustificationText() == null
                || appealRequest.clinicalJustificationText().trim().length() < 10) {
            throw new IllegalArgumentException("Appeal requires claimId and clinicalJustificationText of at least 10 characters");
        }
        throw authorityUnavailable();
    }

    public List<ClearinghouseClaimRecord> listClaimsByStatus(String status) {
        requireFacility(null);
        // An unavailable claim store is not evidence of an empty claim history.
        throw authorityUnavailable();
    }
}
