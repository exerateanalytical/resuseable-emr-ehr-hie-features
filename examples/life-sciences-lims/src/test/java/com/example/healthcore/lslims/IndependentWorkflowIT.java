package com.example.healthcore.lslims;

import com.opeshealth.healthcore.lifesciences.lims.domain.LifeSciencesLimsEntities.*;
import com.opeshealth.healthcore.lifesciences.lims.service.LifeSciencesLimsService;
import com.opeshealth.healthcore.lifesciences.lims.service.LifeSciencesLimsService.*;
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

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("workflow-it")
@Testcontainers
@SpringBootTest(classes = LifeSciencesLimsApplication.class,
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
    private LifeSciencesLimsService service;

    @Autowired
    private ElnExperimentRepository repository;

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void enforcesEthicsGateNonPatientScientificSamplesAndLockedElnSignOff() {
        UUID facId = UUID.randomUUID();
        FacilityContext.setFacilityId(facId);

        ResearchStudyEntity study = service.createStudy(new CreateStudyRequest(
                "STUDY-DEMO-2026", "Synthetic material stability", "Dr. Amina", "v1.2"));

        // Blocked before Ethics/IRB approval
        assertThrows(IllegalStateException.class, () -> service.registerScientificSample(
                new RegisterSampleRequest(study.getId(), "SMP-001", "CELL_LINE", "SYNTHETIC-SOURCE", "TEST_SAMPLE", null, "tech.1", "INC-2")));

        assertEquals("ACTIVE", service.approveEthicsAndActivate(study.getId(), "IRB-TEST-044").getStatus());

        ScientificSampleEntity sample = service.registerScientificSample(
                new RegisterSampleRequest(study.getId(), "SMP-001", "CELL_LINE", "SYNTHETIC-SOURCE", "TEST_SAMPLE", null, "tech.1", "INC-2"));
        assertEquals("CELL_LINE", sample.getSourceClassification());

        ElnExperimentEntity exp = service.recordElnExperiment(new RecordElnExperimentRequest(
                study.getId(), "EXP-01", "LCMS-02", "## Protocol\nIC50 assay completed.", "{\"ic50Nm\":12.4}", "scientist.sam"));

        // Author cannot self-review ELN
        assertThrows(SecurityException.class, () -> service.reviewAndSignEln(exp.getId(), "scientist.sam"));

        assertNotNull(service.reviewAndSignEln(exp.getId(), "pi.amina").getReviewSigSha256());

        // Locked ELN cannot be mutated
        assertThrows(IllegalStateException.class, () -> service.amendElnExperiment(exp.getId(), "Tampered text", "{}"));

        ElnExperimentEntity persisted = repository.findByIdAndFacilityId(exp.getId(), facId).orElseThrow();
        assertEquals("SIGNED_LOCKED", persisted.getStatus());
        UUID otherFacility = UUID.randomUUID();
        FacilityContext.setFacilityId(otherFacility);
        assertTrue(repository.findByIdAndFacilityId(exp.getId(), otherFacility).isEmpty());
    }
}
