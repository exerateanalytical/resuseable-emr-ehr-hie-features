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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Federated exchange contract. The quickstart host has no verified remote
 * transport, trust registry or consent enforcement. All operational exchange
 * requests therefore fail closed until those dependencies are implemented.
 */
@Service
public class FederatedHieExchangeService {

    public record TrustAnchorRegistrationRequest(
            String communityOid,
            String qhinName,
            String countryCode,
            String x509SubjectDn,
            String certificatePem,
            String gatewayEndpointUrl,
            Set<String> supportedPurposesOfUse
    ) {}

    public record FederatedTrustAnchor(
            UUID anchorId,
            String communityOid,
            String qhinName,
            String countryCode,
            String x509SubjectDn,
            String certificateSha256Thumbprint,
            String gatewayEndpointUrl,
            Set<String> supportedPurposesOfUse,
            boolean active,
            Instant registeredAt
    ) {}

    public record UdapClientRegistrationRequest(
            String communityOid,
            String clientName,
            String softwareStatementJwt,
            String redirectUri,
            Set<String> requestedScopes,
            String purposeOfUse
    ) {}

    public record UdapRegisteredClient(
            String clientId,
            String communityOid,
            String clientName,
            String trustAnchorThumbprint,
            Set<String> grantedScopes,
            String purposeOfUse,
            String tokenEndpointAuthMethod,
            Instant issuedAt
    ) {}

    public record XcpdPatientDiscoveryRequest(
            UUID requestingFacilityId,
            String familyName,
            String givenName,
            String birthDate,
            String gender,
            String nationalIdOrMrn,
            String purposeOfUse,
            List<String> targetCommunityOids
    ) {}

    public record XcpdCommunityPatientMatch(
            String communityOid,
            String qhinName,
            String remotePatientId,
            double matchConfidenceScore,
            String correlationStatus,
            String gatewayEndpointUrl
    ) {}

    public record XcpdDiscoveryResponse(
            UUID correlationTransactionId,
            String purposeOfUse,
            int communitiesQueried,
            int matchedCommunitiesCount,
            List<XcpdCommunityPatientMatch> matches,
            Instant completedAt
    ) {}

    public record XcaDocumentQueryRequest(
            UUID requestingFacilityId,
            String targetCommunityOid,
            String remotePatientId,
            String purposeOfUse,
            String documentClassCode,
            String breakTheGlassToken
    ) {}

    public record XcaDocumentMetadata(
            String documentUniqueId,
            String repositoryUniqueId,
            String homeCommunityId,
            String title,
            String classCode,
            String mimeType,
            String confidentialityCode,
            Instant creationTime
    ) {}

    public record XcaQueryResponse(
            UUID transactionId,
            String homeCommunityId,
            String remotePatientId,
            String purposeOfUse,
            List<XcaDocumentMetadata> documents,
            Instant queriedAt
    ) {}

    public record XcaRetrievedDocument(
            String documentUniqueId,
            String homeCommunityId,
            String mimeType,
            String fhirOrCdaPayload,
            String sha256Checksum,
            Instant retrievedAt
    ) {}

    // Retain the existing construction contract for reference-host clients.
    // No synthetic anchors, identities, documents or success audit events.
    @Autowired
    public FederatedHieExchangeService(@Autowired(required = false) FhirAuditLoggingService fhirAuditLoggingService) {
    }

    public FederatedHieExchangeService() {
        this(null);
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Verified federated exchange is not configured");
    }

    @ClinicalAudit(action = "HIE_UDAP_TRUST_ANCHOR_REGISTER", resourceType = "Organization")
    public FederatedTrustAnchor registerTrustAnchor(TrustAnchorRegistrationRequest request) {
        throw unavailable();
    }

    public List<FederatedTrustAnchor> listTrustAnchors() {
        throw unavailable();
    }

    @ClinicalAudit(action = "HIE_UDAP_DYNAMIC_CLIENT_REGISTER", resourceType = "Endpoint")
    public UdapRegisteredClient registerUdapClient(UdapClientRegistrationRequest request) {
        throw unavailable();
    }

    @ClinicalAudit(action = "HIE_XCPD_DISCOVERY", resourceType = "Patient")
    public XcpdDiscoveryResponse discoverPatientAcrossCommunities(XcpdPatientDiscoveryRequest request) {
        throw unavailable();
    }

    @ClinicalAudit(action = "HIE_XCA_QUERY", resourceType = "DocumentReference")
    public XcaQueryResponse queryCrossCommunityDocuments(XcaDocumentQueryRequest request) {
        throw unavailable();
    }

    @ClinicalAudit(action = "HIE_XCA_RETRIEVE", resourceType = "DocumentReference")
    public XcaRetrievedDocument retrieveCrossCommunityDocument(String homeCommunityId, String documentUniqueId) {
        throw unavailable();
    }
}
