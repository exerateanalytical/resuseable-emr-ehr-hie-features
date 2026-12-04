package com.example.healthcore.pharmamfg;

import com.opeshealth.healthcore.pharma.manufacturing.domain.PharmaManufacturingEntities.*;
import com.opeshealth.healthcore.pharma.manufacturing.service.PharmaManufacturingService;
import com.opeshealth.healthcore.pharma.manufacturing.service.PharmaManufacturingService.*;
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
import java.time.LocalDate;
import java.util.List;
import org.springframework.security.access.AccessDeniedException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("workflow-it")
@Testcontainers
@SpringBootTest(classes = PharmaManufacturingApplication.class,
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
    private PharmaManufacturingService service;

    @Autowired
    private ElectronicBatchRecordRepository repository;

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void enforcesMakerCheckerFormulaApprovalLineClearanceDualWitnessAndQaRelease() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);

        PharmaProductEntity prod = service.registerProduct(new CreateProductRequest(
                "FG-AMOX-500", "Amoxicillin 500mg Capsules", "FINISHED_GOOD",
                "CAPSULE", "500mg", "15-25C DRY", 36));

        MasterFormulaEntity formula = service.createMasterFormula(new CreateMasterFormulaRequest(
                prod.getId(), "MF-AMOX-500", "v1.0", new BigDecimal("100000"), "CAPSULES",
                "[{\"material\":\"API-AMOX\",\"qtyKg\":50}]", "[\"Granulate\",\"Encapsulate\"]", "formulator.alice"));

        // Self-approval violates maker-checker segregation of duties
        assertThrows(SecurityException.class, () ->
                service.approveMasterFormula(formula.getId(), "formulator.alice", "SELF_APPROVE"));

        // Unapproved formula blocks batch creation
        assertThrows(IllegalStateException.class, () -> service.createBatchOrder(new CreateBatchOrderRequest(
                formula.getId(), "PO-2026-01", "BN-2026-001", "BMR", "LINE-A",
                new BigDecimal("100000"), LocalDate.now(), LocalDate.now().plusYears(3), "op.bob")));

        // Independent QA approver signs master formula
        MasterFormulaEntity approved = service.approveMasterFormula(formula.getId(), "qa.director", "APPROVED_FOR_GMP");
        assertEquals("APPROVED", approved.getApprovalStatus());
        assertNotNull(approved.getApprovalSigSha256());

        ElectronicBatchRecordEntity batch = service.createBatchOrder(new CreateBatchOrderRequest(
                formula.getId(), "PO-2026-01", "BN-2026-001", "BMR", "LINE-A",
                new BigDecimal("100000"), LocalDate.now(), LocalDate.now().plusYears(3), "op.bob"));

        // Dispensing blocked prior to line clearance
        assertThrows(IllegalStateException.class, () -> service.recordWeighedMaterial(batch.getId(),
                new RecordMaterialWeighingRequest("API-AMOX", "LOT-API-99", new BigDecimal("50"),
                        new BigDecimal("50.02"), "KG", "SCALE-01", "op.bob", "checker.claire")));

        service.verifyLineClearance(batch.getId(), "qa.inspector");
        assertTrue(repository.findByIdAndFacilityId(batch.getId(), facId).orElseThrow().isLineClearanceVerified());

        // Same-person weighing witness rejected
        assertThrows(SecurityException.class, () -> service.recordWeighedMaterial(batch.getId(),
                new RecordMaterialWeighingRequest("API-AMOX", "LOT-API-99", new BigDecimal("50"),
                        new BigDecimal("50.02"), "KG", "SCALE-01", "op.bob", "op.bob")));

        MaterialDispensingEntity dispensed = service.recordWeighedMaterial(batch.getId(),
                new RecordMaterialWeighingRequest("API-AMOX", "LOT-API-99", new BigDecimal("50"),
                        new BigDecimal("50.02"), "KG", "SCALE-01", "op.bob", "checker.claire"));

        InProcessControlEntity ipc = service.recordInProcessControl(batch.getId(), new RecordIpcRequest(
                "ENCAPSULATION", "Average Fill Weight", new BigDecimal("502.5"),
                new BigDecimal("490.0"), new BigDecimal("510.0"), "mg", "ipc.tech"));
        assertTrue(ipc.isWithinSpec());

        service.reconcileYieldAndSubmitToQa(batch.getId(), new BigDecimal("98500"));
        assertEquals(0, new BigDecimal("98.50").compareTo(repository.findByIdAndFacilityId(batch.getId(), facId).orElseThrow().getYieldPercent()));

        // Operator cannot QA-release their own batch
        assertThrows(SecurityException.class, () -> service.recordQaDisposition(batch.getId(),
                new QaBatchDispositionRequest("op.bob", "RELEASED", "SELF_RELEASE")));

        ElectronicBatchRecordEntity released = service.recordQaDisposition(batch.getId(),
                new QaBatchDispositionRequest("qp.marie", "RELEASED", "QUALIFIED_PERSON_RELEASE"));
        assertEquals("RELEASED", released.getBatchStatus());
        assertNotNull(released.getQaSignatureSha256());

        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, service::listBatches);

        ElectronicBatchRecordEntity persisted = repository.findByIdAndFacilityId(batch.getId(), facId).orElseThrow();
        assertEquals("RELEASED", persisted.getBatchStatus());
        UUID otherFacility = UUID.randomUUID();
        FacilityContext.setFacilityId(otherFacility);
        assertTrue(repository.findByIdAndFacilityId(batch.getId(), otherFacility).isEmpty());
        assertTrue(service.listBatches().isEmpty());
    }
}
