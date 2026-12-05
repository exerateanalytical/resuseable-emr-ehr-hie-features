package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.hie.domain.HieEntities.IheDocumentEntity;
import com.opeshealth.healthcore.hie.service.HieInteropService;
import com.opeshealth.healthcore.hie.service.HieInteropService.IheDocumentRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.InteroperabilityIheStarter.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class IheProfileFixtureTest {

    @AfterEach
    void tearDown() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void validatesAndPublishesIheMhdDocumentAndQueriesPixmCrossReference() {
        UUID facId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        authenticate(facId, true);

        HieInteropService hie = mock(HieInteropService.class);
        IheDocumentRepository docRepo = mock(IheDocumentRepository.class);
        when(docRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(hie.ihePixmLookup(patientId, "urn:oid:2.16.840.1.113883.4.1"))
                .thenReturn(Map.of("patientId", patientId, "crossReferences", List.of("CM-NID-001")));

        MhdPublicationAuthority authority = mock(MhdPublicationAuthority.class);
        when(authority.mayPublish(any(), eq(facId), any())).thenReturn(true);
        IheProfileRegistryService service = new IheProfileRegistryService(hie, docRepo, authority);
        IheDocumentEntity doc = service.validateAndPublishMhdDocument(new IheMhdPublishSubmission(
                facId, patientId, "34133-9", "34133-9", "urn:example:synthetic-xml-format",
                "application/xml", "1.2.826.0.1.3680043.10.942.9", "<ClinicalDocument/>"));
        assertNotNull(doc.getSha256Hash());
        assertEquals(64, doc.getSha256Hash().length());
        assertEquals("e51087e000325adba51f8b8c70dd2359b18c939b11b212a0461c2952882895a0", doc.getSha256Hash());
        assertEquals(facId, doc.getFacilityId());
        assertEquals(patientId, doc.getPatientId());
        assertEquals("34133-9", doc.getDocumentTypeLoinc());
        assertEquals("34133-9", doc.getMhdClassCode());
        assertEquals("urn:example:synthetic-xml-format", doc.getMhdFormatCode());
        assertEquals("1.2.826.0.1.3680043.10.942.9", doc.getMhdRepositoryUniqueId());
        assertEquals("application/xml", doc.getContentType());
        assertEquals("PENsaW5pY2FsRG9jdW1lbnQvPg==", doc.getContentUrlOrBase64());
        verify(docRepo).save(doc);

        Map<String, Object> pix = service.queryPixmCrossReference(patientId, "urn:oid:2.16.840.1.113883.4.1");
        assertEquals(patientId, pix.get("patientId"));
    }

    @Test
    void missingAuthorityAndRejectedPatientNeverPersist() {
        UUID facility = UUID.randomUUID();
        authenticate(facility, true);
        HieInteropService hie = mock(HieInteropService.class);
        IheDocumentRepository repo = mock(IheDocumentRepository.class);
        IheMhdPublishSubmission request = submission(facility, "synthetic");
        assertThrows(AccessDeniedException.class,
                () -> new IheProfileRegistryService(hie, repo).validateAndPublishMhdDocument(request));
        MhdPublicationAuthority authority = mock(MhdPublicationAuthority.class);
        assertThrows(AccessDeniedException.class,
                () -> new IheProfileRegistryService(hie, repo, authority).validateAndPublishMhdDocument(request));
        verifyNoInteractions(repo);
    }

    @Test
    void foreignOrUnscopedCallerCannotReachAuthorityOrRepository() {
        UUID facility = UUID.randomUUID();
        HieInteropService hie = mock(HieInteropService.class);
        IheDocumentRepository repo = mock(IheDocumentRepository.class);
        MhdPublicationAuthority authority = mock(MhdPublicationAuthority.class);
        IheProfileRegistryService service = new IheProfileRegistryService(hie, repo, authority);
        assertThrows(AccessDeniedException.class,
                () -> service.validateAndPublishMhdDocument(submission(facility, "synthetic")));
        FacilityContext.setFacilityId(facility);
        assertThrows(AccessDeniedException.class,
                () -> service.validateAndPublishMhdDocument(submission(facility, "synthetic")));
        authenticate(facility, true);
        assertThrows(AccessDeniedException.class,
                () -> service.validateAndPublishMhdDocument(submission(UUID.randomUUID(), "synthetic")));
        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(AccessDeniedException.class,
                () -> service.validateAndPublishMhdDocument(submission(facility, "synthetic")));
        authenticate(facility, false);
        assertThrows(AccessDeniedException.class,
                () -> service.validateAndPublishMhdDocument(submission(facility, "synthetic")));
        verifyNoInteractions(authority, repo);
    }

    @Test
    void missingMetadataOrPayloadCannotBecomeInventedEvidence() {
        UUID facility = UUID.randomUUID();
        authenticate(facility, true);
        IheDocumentRepository repo = mock(IheDocumentRepository.class);
        MhdPublicationAuthority authority = mock(MhdPublicationAuthority.class);
        IheProfileRegistryService service = new IheProfileRegistryService(mock(HieInteropService.class), repo, authority);
        assertThrows(IllegalArgumentException.class,
                () -> service.validateAndPublishMhdDocument(submission(facility, " ")));
        assertThrows(IllegalArgumentException.class,
                () -> service.validateAndPublishMhdDocument(new IheMhdPublishSubmission(
                        facility, UUID.randomUUID(), null, "34133-9", "format", "text/plain", "1.2.3", "synthetic")));
        assertThrows(IllegalArgumentException.class,
                () -> service.validateAndPublishMhdDocument(submission(facility, "a".repeat(1_048_577))));
        verifyNoInteractions(authority, repo);
    }

    @Test
    void legacyJsonCannotInjectServerRecordedMetadata() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        IheDocumentEntity doc = mapper.readValue("""
                {"mhdClassCode":"forged","mhdFormatCode":"forged",
                 "mhdRepositoryUniqueId":"forged","sha256Hash":"forged"}
                """, IheDocumentEntity.class);
        assertNull(doc.getMhdClassCode());
        assertNull(doc.getMhdFormatCode());
        assertNull(doc.getMhdRepositoryUniqueId());
        assertNull(doc.getSha256Hash());
    }

    private static IheMhdPublishSubmission submission(UUID facility, String payload) {
        return new IheMhdPublishSubmission(facility, UUID.randomUUID(), "class", "34133-9",
                "urn:example:format", "text/plain", "1.2.3", payload);
    }

    private static void authenticate(UUID facility, boolean write) {
        FacilityContext.setFacilityId(facility);
        Jwt jwt = Jwt.withTokenValue("synthetic-fixture").header("alg", "RS256")
                .claim("sub", "synthetic-user").claim("facility_id", facility.toString()).build();
        var permissions = new ArrayList<SimpleGrantedAuthority>();
        permissions.add(new SimpleGrantedAuthority("PERM_patient:read"));
        if (write) permissions.add(new SimpleGrantedAuthority("PERM_patient:write"));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, permissions));
    }
}
