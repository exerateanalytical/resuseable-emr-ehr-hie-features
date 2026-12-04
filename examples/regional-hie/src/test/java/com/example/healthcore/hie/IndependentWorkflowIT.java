package com.example.healthcore.hie;

import ca.uhn.fhir.context.FhirContext;
import com.opeshealth.healthcore.hie.service.HieInteropService;
import org.hl7.fhir.r4.model.Bundle;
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
@SpringBootTest(classes = RegionalHieApplication.class,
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
    private HieInteropService hie;

    @AfterEach
    void clearFacility() {
        FacilityContext.clear();
    }

    @Test
    void storesPatientInRegionalExchangeAndRejectsForeignReads() {
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        UUID patient = registerSyntheticPatient();
        assertTrue(hie.generateIpsSummaryBundle(patient).contains(patient.toString()));
        assertTrue(hie.exportPatientsNdjson().contains(patient.toString()));

        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(java.util.NoSuchElementException.class, () -> hie.generateIpsSummaryBundle(patient));
        assertFalse(hie.exportPatientsNdjson().contains(patient.toString()));
        FacilityContext.clear();
        assertThrows(org.springframework.security.access.AccessDeniedException.class, hie::exportPatientsNdjson);
    }

    private UUID registerSyntheticPatient() {
        String response = hie.processFhirTransactionBundle("""
                {"resourceType":"Bundle","type":"transaction","entry":[{
                  "request":{"method":"POST","url":"Patient"},
                  "resource":{"resourceType":"Patient","active":true,"birthDate":"1980-01-01","name":[{"family":"Synthetic","given":["Patient"]}]}
                }]}
                """);
        var result = FhirContext.forR4Cached().newJsonParser().parseResource(Bundle.class, response);
        assertEquals("201 Created", result.getEntryFirstRep().getResponse().getStatus());
        return UUID.fromString(result.getEntryFirstRep().getResponse().getLocation().substring("Patient/".length()));
    }
}
