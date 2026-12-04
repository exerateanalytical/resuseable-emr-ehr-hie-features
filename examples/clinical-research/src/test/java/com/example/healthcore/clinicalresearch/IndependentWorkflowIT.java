package com.example.healthcore.clinicalresearch;

import com.opeshealth.healthcore.clinicalresearch.domain.ClinicalResearchEntities.*;
import com.opeshealth.healthcore.clinicalresearch.service.ClinicalResearchService;
import com.opeshealth.healthcore.clinicalresearch.service.ClinicalResearchService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("workflow-it")
@Testcontainers
@SpringBootTest(classes = ClinicalResearchEdcApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(IndependentWorkflowIT.RejectAllJwtDecoderTestConfig.class)
class IndependentWorkflowIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        props.add("spring.datasource.username", POSTGRES::getUsername);
        props.add("spring.datasource.password", POSTGRES::getPassword);
        props.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        props.add("spring.liquibase.enabled", () -> "true");
    }

    /**
     * This isolated domain-integration test does not authenticate any HTTP request.
     * A fail-closed decoder keeps the OAuth2 security chain bootable without
     * external OIDC connectivity; separate actual-JWT HTTP tests remain required.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class RejectAllJwtDecoderTestConfig {
        @Bean
        JwtDecoder testJwtDecoder() {
            return token -> { throw new JwtException("No JWTs accepted by this domain-only integration test"); };
        }

    }

    @Autowired
    private ClinicalResearchService service;

    @Autowired
    private EcrfEntryRepository repository;

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void enforcesEligibilityEconsentQueryLockSaeIpAccountabilityAndExports() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);

        assertThrows(IllegalStateException.class, () -> service.enrollSubject(
                new EnrollSubjectRequest("TRIAL-01", "SITE01", "SUBJ-01", "ARM-A", true, "")));

        TrialSubjectEntity sub = service.enrollSubject(
                new EnrollSubjectRequest("TRIAL-01", "SITE01", "SUBJ-01", "ARM-A", true, "ICF-v2.1"));

        EcrfEntryEntity ecrf = service.captureEcrfVisit(new CaptureEcrfRequest(sub.getId(), "WEEK4", "VS", "{\"sysbp\":122}"));

        service.raiseDataQuery(ecrf.getId());
        assertThrows(IllegalStateException.class, () -> service.signAndLockEcrf(ecrf.getId(), "pi.dr.ngono"));

        service.resolveDataQuery(ecrf.getId(), "{\"sysbp\":120}");
        assertNotNull(service.signAndLockEcrf(ecrf.getId(), "pi.dr.ngono").getPiSigSha256());

        SafetyEventEntity sae = service.reportSafetyEvent(new ReportSafetyEventRequest(
                sub.getId(), "SAE", "Anaphylactic reaction", true, "PROBABLE", "crc.01"));
        assertTrue(sae.isExpeditedReportRequired());

        // Investigational Product accountability + maker-checker witness signature on destruction
        InvestigationalProductLedgerEntity kit = service.dispenseInvestigationalProduct(
                new DispenseIpRequest(sub.getId(), "KIT-0042", "LOT-2026A", 30, "pharm.trial.01"));
        assertThrows(SecurityException.class, () -> service.reconcileInvestigationalProduct(kit.getId(),
                new ReconcileIpRequest(4, 2, "pharm.trial.01", "pharm.trial.01")));
        InvestigationalProductLedgerEntity destroyed = service.reconcileInvestigationalProduct(kit.getId(),
                new ReconcileIpRequest(4, 2, "pharm.trial.01", "qa.witness.02"));
        assertEquals("DESTROYED", destroyed.getStatus());
        assertNotNull(destroyed.getWitnessSigSha256());

        // De-identified CDISC SDTM, CDASH/ADaM, and OMOP CDM exports
        Map<String, Object> sdtm = service.exportDeidentifiedCdiscSdtm("TRIAL-01");
        assertEquals(true, sdtm.get("deidentified"));
        assertEquals(1, sdtm.get("subjectCount"));

        Map<String, Object> adam = service.exportDeidentifiedCdiscCdashAndAdam("TRIAL-01");
        assertEquals(true, adam.get("deidentified"));
        assertEquals(1, adam.get("adslRecordCount"));

        Map<String, Object> omop = service.exportDeidentifiedOmopCdm("TRIAL-01");
        assertEquals(true, omop.get("deidentified"));
        assertEquals(1, omop.get("personCount"));

        EcrfEntryEntity persisted = repository.findByIdAndFacilityId(ecrf.getId(), facId).orElseThrow();
        assertEquals("LOCKED", persisted.getStatus());
        UUID otherFacility = UUID.randomUUID();
        FacilityContext.setFacilityId(otherFacility);
        assertTrue(repository.findByIdAndFacilityId(ecrf.getId(), otherFacility).isEmpty());
    }
}
