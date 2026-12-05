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
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Electronic Prior Authorization (HL7 Da Vinci PAS / CRD / DTR) &amp; Real-Time Coverage Eligibility
 * ({@code CoverageEligibilityRequest} / {@code CoverageEligibilityResponse}) Service.
 *
 * <p>Reference API contract only until an authenticated payer authority and durable evidence
 * store are wired. Unavailable evidence is neither eligibility nor a denial of coverage.</p>
 *
 * @author Jude Nshome — Opes Health Systems (nshome@opesware.com)
 */
@Service
public class PriorAuthAndEligibilityService {

    public enum PriorAuthDecision {
        APPROVED,
        PENDED_MEDICAL_REVIEW,
        DENIED
    }

    public record PatientCoveragePlanRequest(
            UUID facilityId,
            UUID patientId,
            String payerName,
            String memberSubscriberId,
            String planTierCode,
            BigDecimal annualBenefitLimitXaf,
            BigDecimal utilizedAmountXaf,
            double patientCopayPercent,
            LocalDate coverageStartDate,
            LocalDate coverageEndDate
    ) {}

    public record PatientCoveragePlan(
            UUID coverageId,
            UUID facilityId,
            UUID patientId,
            String payerName,
            String memberSubscriberId,
            String planTierCode,
            BigDecimal annualBenefitLimitXaf,
            BigDecimal utilizedAmountXaf,
            BigDecimal remainingBenefitXaf,
            double patientCopayPercent,
            LocalDate coverageStartDate,
            LocalDate coverageEndDate,
            boolean active
    ) {}

    public record EligibilityCheckRequest(
            UUID facilityId,
            UUID patientId,
            String serviceCategoryCode,
            BigDecimal estimatedServiceCostXaf
    ) {}

    public record EligibilityVerificationResponse(
            UUID verificationId,
            UUID patientId,
            UUID coverageId,
            String payerName,
            String memberSubscriberId,
            boolean coverageActiveInForce,
            String serviceCategoryCode,
            boolean benefitCovered,
            BigDecimal estimatedServiceCostXaf,
            BigDecimal payerCoveredPortionXaf,
            BigDecimal estimatedPatientCopayXaf,
            BigDecimal remainingAnnualCapAfterServiceXaf,
            boolean priorAuthorizationRequired,
            String fhirCoverageEligibilityResponseJson,
            Instant verifiedAt
    ) {}

    public record PriorAuthSubmissionRequest(
            UUID facilityId,
            UUID patientId,
            String procedureOrMedicationCode,
            String procedureOrMedicationDisplay,
            String primaryIcd10DiagnosisCode,
            String clinicalJustificationSummary,
            boolean conservativeTherapyAttemptedOrExempt,
            BigDecimal requestedAmountXaf,
            String orderingPractitionerId
    ) {}

    public record PriorAuthorizationAdjudication(
            UUID priorAuthId,
            String preAuthReferenceNumber,
            UUID facilityId,
            UUID patientId,
            String procedureOrMedicationCode,
            String procedureOrMedicationDisplay,
            String primaryIcd10DiagnosisCode,
            PriorAuthDecision decision,
            BigDecimal approvedAmountXaf,
            LocalDate validUntilDate,
            String adjudicationRationale,
            String fhirClaimResponseJson,
            Instant adjudicatedAt
    ) {}

    @Autowired
    public PriorAuthAndEligibilityService(
            @Autowired(required = false) FhirAuditLoggingService fhirAuditLoggingService) {
        // Retain the existing injection contract. No successful payer audit may be
        // produced by this reference host without an authoritative payer response.
    }

    public PriorAuthAndEligibilityService() {
        this(null);
    }

    private static UUID requireFacility(UUID requested) {
        UUID active = FacilityContext.getFacilityId().orElseThrow(() ->
                new AccessDeniedException("Active facility context required for payer operations"));
        if (requested != null && !active.equals(requested)) {
            throw new AccessDeniedException("Requested facility does not match active facility context");
        }
        return active;
    }

    private static ResponseStatusException authorityUnavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Authoritative payer evidence unavailable; no coverage or authorization decision was made");
    }

    @ClinicalAudit(action = "COVERAGE_PLAN_REGISTER", resourceType = "Coverage")
    public PatientCoveragePlan registerPatientCoverage(PatientCoveragePlanRequest request) {
        if (request == null || request.patientId() == null) {
            throw new IllegalArgumentException("PatientCoveragePlanRequest with patientId is required");
        }
        requireFacility(request.facilityId());
        if (request.memberSubscriberId() == null || request.memberSubscriberId().isBlank()) {
            throw new IllegalArgumentException("memberSubscriberId is required");
        }
        // A caller assertion is not proof of coverage. Never manufacture or store an active plan.
        throw authorityUnavailable();
    }

    @ClinicalAudit(action = "FHIR_COVERAGE_ELIGIBILITY_VERIFY", resourceType = "CoverageEligibilityResponse")
    public EligibilityVerificationResponse verifyCoverageEligibility(EligibilityCheckRequest request) {
        if (request == null || request.patientId() == null) {
            throw new IllegalArgumentException("EligibilityCheckRequest with patientId is required");
        }
        requireFacility(request.facilityId());
        // Unknown coverage is not inactive coverage, zero benefit or a positive eligibility result.
        throw authorityUnavailable();
    }

    @ClinicalAudit(action = "FHIR_PRIOR_AUTH_ADJUDICATE", resourceType = "ClaimResponse")
    public PriorAuthorizationAdjudication submitPriorAuthorization(PriorAuthSubmissionRequest request) {
        if (request == null || request.patientId() == null) {
            throw new IllegalArgumentException("PriorAuthSubmissionRequest with patientId is required");
        }
        requireFacility(request.facilityId());
        if (request.procedureOrMedicationCode() == null || request.procedureOrMedicationCode().isBlank()) {
            throw new IllegalArgumentException("procedureOrMedicationCode is required");
        }
        if (request.primaryIcd10DiagnosisCode() == null || request.primaryIcd10DiagnosisCode().isBlank()) {
            throw new IllegalArgumentException("primaryIcd10DiagnosisCode is required for clinical necessity review");
        }
        // No local auto-approval, denial, submission receipt or reference number without payer evidence.
        throw authorityUnavailable();
    }

    public List<PriorAuthorizationAdjudication> listPatientPriorAuthorizations(UUID patientId) {
        requireFacility(null);
        if (patientId == null) {
            throw new IllegalArgumentException("patientId is required");
        }
        // Do not imply that the patient has no prior authorizations when history is unavailable.
        throw authorityUnavailable();
    }
}
