package com.opeshealth.healthcore.quickstart.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FederatedHieUnavailableRegressionTest {
    private final FhirAuditLoggingService audit = mock(FhirAuditLoggingService.class);
    private final FederatedHieExchangeService service = new FederatedHieExchangeService(audit);
    private final UUID facility = UUID.randomUUID();

    private void unavailable(Executable action) {
        var failure = assertThrows(ResponseStatusException.class, action);
        assertEquals(503, failure.getStatusCode().value());
        assertEquals("Verified federated exchange is not configured", failure.getReason());
        verifyNoInteractions(audit);
    }

    @Test
    void noSeededOrCallerSuppliedTrustAnchorIsAccepted() {
        unavailable(service::listTrustAnchors);
        unavailable(() -> service.registerTrustAnchor(
                new FederatedHieExchangeService.TrustAnchorRegistrationRequest(
                        "1.2.3.4", "Synthetic", "CM", "CN=Synthetic", "not-a-certificate",
                        "https://example.invalid", Set.of("TREAT"))));
        unavailable(service::listTrustAnchors);
    }

    @Test
    void syntacticJwtCannotCreateTrustedClient() {
        unavailable(() -> service.registerUdapClient(
                new FederatedHieExchangeService.UdapClientRegistrationRequest(
                        "1.2.3.4", "Synthetic", "hdr.payload.sig", "https://example.invalid",
                        Set.of("system/Patient.rs"), "TREAT")));
    }

    @Test
    void discoveryCannotGenerateRemotePatientEvidence() {
        unavailable(() -> service.discoverPatientAcrossCommunities(
                new FederatedHieExchangeService.XcpdPatientDiscoveryRequest(
                        facility, "Synthetic", "Patient", "2000-01-01", null, null,
                        "TREAT", List.of("1.2.3.4"))));
    }

    @Test
    void queryAndRetrieveCannotGenerateClinicalDocuments() {
        unavailable(() -> service.queryCrossCommunityDocuments(
                new FederatedHieExchangeService.XcaDocumentQueryRequest(
                        facility, "1.2.3.4", "synthetic-patient", "TREAT", null, null)));
        unavailable(() -> service.retrieveCrossCommunityDocument("1.2.3.4", "synthetic-document"));
    }

    @Test
    void alternateConstructorCannotEnableSimulation() {
        unavailable(() -> new FederatedHieExchangeService().listTrustAnchors());
    }

    @Test
    void controllerCannotReturnSuccessfulFederatedExchange() {
        var controller = new com.opeshealth.healthcore.quickstart.web.FederatedHieExchangeController(service);
        unavailable(controller::listTrustAnchors);
        unavailable(() -> controller.registerTrustAnchor(
                new FederatedHieExchangeService.TrustAnchorRegistrationRequest(
                        "1.2.3.4", "Synthetic", "CM", "CN=Synthetic", "not-a-certificate",
                        "https://example.invalid", Set.of("TREAT"))));
        unavailable(() -> controller.registerUdapClient(
                new FederatedHieExchangeService.UdapClientRegistrationRequest(
                        "1.2.3.4", "Synthetic", "hdr.payload.sig", "https://example.invalid",
                        Set.of("system/Patient.rs"), "TREAT")));
        unavailable(() -> controller.discoverPatientAcrossCommunities(
                new FederatedHieExchangeService.XcpdPatientDiscoveryRequest(
                        facility, "Synthetic", "Patient", "2000-01-01", null, null,
                        "TREAT", List.of("1.2.3.4"))));
        unavailable(() -> controller.queryCrossCommunityDocuments(
                new FederatedHieExchangeService.XcaDocumentQueryRequest(
                        facility, "1.2.3.4", "synthetic-patient", "TREAT", null, null)));
        unavailable(() -> controller.retrieveCrossCommunityDocument("1.2.3.4", "synthetic-document"));
    }
}
