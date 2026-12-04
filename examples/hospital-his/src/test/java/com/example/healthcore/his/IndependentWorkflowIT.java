package com.example.healthcore.his;

import com.opeshealth.healthcore.emr.domain.EmrEntities.WardBedEntity;
import com.opeshealth.healthcore.emr.service.EmrClinicalWorkflowService;
import com.opeshealth.healthcore.emr.service.EmrClinicalWorkflowService.WardBedRepository;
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
@SpringBootTest(classes = ComposableHospitalHisApplication.class,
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
    private EmrClinicalWorkflowService emr;

    @Autowired
    private WardBedRepository beds;

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void persistsAdmissionBedTransferDischargeAndDeniesForeignFacility() {
        UUID facility = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        var encounter = emr.startEncounter(facility, patient, "IMP", "SYNTHETIC-WARD");
        WardBedEntity first = createBed(facility, "1");
        WardBedEntity second = createBed(facility, "2");

        var admission = emr.admitPatient(facility, encounter.getId(), patient, first.getId());
        assertTrue(beds.findById(first.getId()).orElseThrow().isOccupied());

        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(SecurityException.class, () -> emr.transferBed(admission.getId(), second.getId()));
        FacilityContext.setFacilityId(facility);
        emr.transferBed(admission.getId(), second.getId());
        assertFalse(beds.findById(first.getId()).orElseThrow().isOccupied());
        assertTrue(beds.findById(second.getId()).orElseThrow().isOccupied());

        var discharged = emr.dischargePatient(admission.getId(), "HOME", "Synthetic discharge", null);
        assertNotNull(discharged.getDischargedAt());
        assertFalse(beds.findById(second.getId()).orElseThrow().isOccupied());
    }

    private WardBedEntity createBed(UUID facility, String bedNumber) {
        WardBedEntity bed = new WardBedEntity();
        bed.setFacilityId(facility);
        bed.setWardCode("SYNTHETIC-WARD");
        bed.setBedNumber(bedNumber);
        return beds.save(bed);
    }
}
