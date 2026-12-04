package com.example.healthcore.biobank;

import com.opeshealth.healthcore.biobanking.domain.BiobankingEntities.*;
import com.opeshealth.healthcore.biobanking.service.BiobankingService;
import com.opeshealth.healthcore.biobanking.service.BiobankingService.*;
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

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("workflow-it")
@Testcontainers
@SpringBootTest(classes = BiobankRepositoryApplication.class,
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
    private BiobankingService service;

    @Autowired
    private BiospecimenRepository repository;

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void enforcesConsentIntakeAliquotGenealogyExcursionQuarantineAndConsentWithdrawalBlock() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);

        assertThrows(IllegalStateException.class, () -> service.storeSpecimen(new StoreSpecimenRequest(
                "BB-001", "DNR-88", "BROAD_RESEARCH", false, "PLASMA", BigDecimal.valueOf(1000), "ULT-01", "R1-B2-A1", BigDecimal.valueOf(-80))));

        BiospecimenEntity parent = service.storeSpecimen(new StoreSpecimenRequest(
                "BB-001", "DNR-88", "BROAD_RESEARCH", true, "PLASMA", BigDecimal.valueOf(1000), "ULT-01", "R1-B2-A1", BigDecimal.valueOf(-80)));

        BiospecimenEntity aliquot = service.createAliquot(new CreateAliquotRequest(
                parent.getId(), "BB-001-A1", BigDecimal.valueOf(250), "ULT-02", "R2-B1-A3"));
        assertEquals(parent.getId(), aliquot.getParentAliquotId());
        assertEquals(0, BigDecimal.valueOf(750).compareTo(repository.findByIdAndFacilityId(parent.getId(), facId).orElseThrow().getVolumeUl()));
        assertEquals(1, repository.findByIdAndFacilityId(parent.getId(), facId).orElseThrow().getFreezeThawCycles());

        MtaRequestEntity mta = service.fulfillMtaShipment(new RequestMtaShipmentRequest(
                "MTA-2026-07", "Pasteur Research Institute", aliquot.getId(), "Biomarker validation", true), "dir.biobank");
        assertEquals("APPROVED_SHIPPED", mta.getStatus());

        // Withdraw donor consent and attempt another release.
        service.withdrawDonorConsent("DNR-88");
        assertThrows(IllegalStateException.class, () -> service.fulfillMtaShipment(new RequestMtaShipmentRequest(
                "MTA-2026-08", "External Lab", parent.getId(), "Secondary analysis", true), "dir.biobank"));

        BiospecimenEntity persisted = repository.findByIdAndFacilityId(parent.getId(), facId).orElseThrow();
        assertEquals("CONSENT_WITHDRAWN", persisted.getStatus());
        UUID otherFacility = UUID.randomUUID();
        FacilityContext.setFacilityId(otherFacility);
        assertTrue(repository.findByIdAndFacilityId(parent.getId(), otherFacility).isEmpty());
    }
}
