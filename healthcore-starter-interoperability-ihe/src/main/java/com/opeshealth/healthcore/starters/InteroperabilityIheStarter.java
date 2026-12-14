/*
 * =============================================================================
 * Opes HealthCore SDK — IHE PIXm, PDQm, MHD DocumentReference & mCSD Starter
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.hie.autoconfigure.HieInteropAutoConfiguration;
import com.opeshealth.healthcore.hie.domain.HieEntities.IheDocumentEntity;
import com.opeshealth.healthcore.hie.service.HieInteropService;
import com.opeshealth.healthcore.hie.security.HieInteropSecurityConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import com.opeshealth.healthcore.hie.service.HieInteropService.IheDocumentRepository;
import com.opeshealth.healthcore.security.audit.ClinicalAudit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Local IHE-oriented document registry adapter and delegated PIXm lookup.
 * A recorded digest is not proof of clinical provenance or IHE profile conformance.
 */
@AutoConfiguration(after = HieInteropAutoConfiguration.class)
public class InteroperabilityIheStarter {

    public record IheMhdPublishSubmission(
            UUID facilityId,
            UUID patientId,
            String classCode,
            String typeLoincCode,
            String formatCode,
            String mimeType,
            String repositoryUniqueId,
            String documentPayloadContent
    ) {}

    /** Trusted host policy verifies patient membership, actor authorization, document provenance,
     * actual payload and profile metadata. No default implementation grants publication. */
    @FunctionalInterface
    public interface MhdPublicationAuthority {
        boolean mayPublish(Authentication actor, UUID facilityId, IheMhdPublishSubmission submission);
    }

    @Bean
    @ConditionalOnMissingBean
    public IheProfileRegistryService iheProfileRegistryService(
            HieInteropService hieInteropService,
            IheDocumentRepository iheDocumentRepository,
            ObjectProvider<MhdPublicationAuthority> authority) {
        return new IheProfileRegistryService(hieInteropService, iheDocumentRepository, authority.getIfUnique());
    }

    @Bean
    @ConditionalOnMissingBean
    public IheProfileRegistryController iheProfileRegistryController(
            IheProfileRegistryService iheProfileRegistryService) {
        return new IheProfileRegistryController(iheProfileRegistryService);
    }

    public static class IheProfileRegistryService {

        private final HieInteropService hieInteropService;
        private final IheDocumentRepository iheDocumentRepository;
        private final MhdPublicationAuthority publicationAuthority;

        public IheProfileRegistryService(
                HieInteropService hieInteropService,
                IheDocumentRepository iheDocumentRepository) {
            this(hieInteropService, iheDocumentRepository, null);
        }

        public IheProfileRegistryService(
                HieInteropService hieInteropService,
                IheDocumentRepository iheDocumentRepository,
                MhdPublicationAuthority publicationAuthority) {
            this.publicationAuthority = publicationAuthority;
            this.hieInteropService = Objects.requireNonNull(hieInteropService, "HieInteropService is required");
            this.iheDocumentRepository = Objects.requireNonNull(iheDocumentRepository, "IheDocumentRepository is required");
        }

        /**
         * Screens local MHD publication metadata (not a complete ITI-65 conformance implementation),
         * computes the SHA-256 digest of the stored UTF-8 bytes, and indexes the
         * {@link IheDocumentEntity} in PostgreSQL.
         */
        @Transactional
        @ClinicalAudit(action = "IHE_MHD_ITI65_PUBLISH", resourceType = "DocumentReference")
        public IheDocumentEntity validateAndPublishMhdDocument(IheMhdPublishSubmission submission) {
            Objects.requireNonNull(submission, "IheMhdPublishSubmission must not be null");
            UUID activeFacilityId = HieInteropService.requireTenantFacilityId();
            Authentication actor = SecurityContextHolder.getContext().getAuthentication();
            if (!HieInteropSecurityConfiguration.hasAuthority(actor, "PERM_patient:read")
                    || !(HieInteropSecurityConfiguration.hasAuthority(actor, "PERM_patient:write")
                    || HieInteropSecurityConfiguration.hasAuthority(actor, "PERM_encounter:sign"))
                    || !HieInteropSecurityConfiguration.extractAssignedFacilityId(actor)
                        .filter(activeFacilityId::equals).isPresent()
                    || !activeFacilityId.equals(submission.facilityId())) {
                throw new AccessDeniedException("Verified facility and clinical write authority required");
            }
            if (submission.patientId() == null) {
                throw new IllegalArgumentException("Patient identifier required");
            }
            String classCode = required(submission.classCode(), 128, "classCode");
            String typeCode = required(submission.typeLoincCode(), 32, "typeLoincCode");
            String formatCode = required(submission.formatCode(), 256, "formatCode");
            String mimeType = required(submission.mimeType(), 80, "mimeType");
            String repository = required(submission.repositoryUniqueId(), 256, "repositoryUniqueId");
            String payload = submission.documentPayloadContent();
            if (payload == null || payload.isBlank() || payload.length() > 1_048_576) {
                throw new IllegalArgumentException("Nonempty bounded textual document required");
            }
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > 1_048_576) {
                throw new IllegalArgumentException("Textual document exceeds local publication limit");
            }
            if (publicationAuthority == null
                    || !publicationAuthority.mayPublish(actor, activeFacilityId, submission)) {
                throw new AccessDeniedException("Trusted patient and document publication approval required");
            }

            IheDocumentEntity doc = new IheDocumentEntity();
            doc.setFacilityId(activeFacilityId);
            doc.setPatientId(submission.patientId());
            doc.setDocumentTypeLoinc(typeCode);
            doc.setTitle("MHD document");
            doc.setContentType(mimeType);
            doc.setContentUrlOrBase64(Base64.getEncoder().encodeToString(bytes));
            doc.recordMhdMetadata(classCode, formatCode, repository, computeSha256Hex(payload));

            return iheDocumentRepository.save(doc);
        }

        /**
         * Executes an IHE PIXm (`$ihe-pix`) patient identifier cross-reference lookup.
         */
        @Transactional(readOnly = true)
        public Map<String, Object> queryPixmCrossReference(UUID patientId, String targetSystem) {
            return hieInteropService.ihePixmLookup(patientId, targetSystem);
        }

        private static String required(String value, int max, String field) {
            if (value == null || value.isBlank() || value.trim().length() > max
                    || !value.equals(value.trim())) {
                throw new IllegalArgumentException("Missing or invalid " + field);
            }
            return value;
        }

        private static String computeSha256Hex(String content) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                return HexFormat.of().formatHex(md.digest(content.getBytes(StandardCharsets.UTF_8)));
            } catch (Exception ex) {
                throw new IllegalStateException("SHA-256 digest computation failed", ex);
            }
        }
    }

    @RestController
    @RequestMapping("/api/v1/ihe")
    @Tag(name = "IHE PIXm, PDQm, MHD & mCSD Profiles", description = "Local MHD document indexing with SHA-256 digest and delegated PIXm lookup; profile conformance not established")
    public static class IheProfileRegistryController {

        private final IheProfileRegistryService iheProfileRegistryService;

        public IheProfileRegistryController(IheProfileRegistryService iheProfileRegistryService) {
            this.iheProfileRegistryService = iheProfileRegistryService;
        }

        @PostMapping("/mhd/validate-and-publish")
        @PreAuthorize("hasAuthority('PERM_patient:read') and (hasAuthority('PERM_patient:write') or hasAuthority('PERM_encounter:sign'))")
        @Operation(summary = "Screen authorized local MHD metadata, compute SHA-256 digest, and persist (tenant-scoped)")
        public IheDocumentEntity publishMhdDocument(@RequestBody IheMhdPublishSubmission submission) {
            return iheProfileRegistryService.validateAndPublishMhdDocument(submission);
        }

        @GetMapping("/pixm/cross-reference/{patientId}")
        @PreAuthorize("hasAuthority('PERM_patient:read')")
        @Operation(summary = "Execute IHE PIXm ($ihe-pix) cross-enterprise patient identifier lookup")
        public Map<String, Object> lookupPixm(
                @PathVariable UUID patientId,
                @RequestParam(required = false) String targetSystem) {
            return iheProfileRegistryService.queryPixmCrossReference(patientId, targetSystem);
        }
    }
}
