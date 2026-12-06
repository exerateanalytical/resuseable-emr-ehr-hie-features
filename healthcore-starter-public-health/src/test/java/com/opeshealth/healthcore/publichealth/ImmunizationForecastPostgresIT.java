package com.opeshealth.healthcore.publichealth;

import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ImmunizationRecordEntity;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ImmunizationForecastPostgresIT {
    private static void migrate(String url, String user, String password, String file) throws Exception {
        try (var conn = DriverManager.getConnection(url, user, password)) {
            var db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(conn));
            try (var changes = new Liquibase("db/changelog/public_health/" + file, new ClassLoaderResourceAccessor(), db)) {
                changes.setChangeLogParameter("uuid_type", "uuid");
                changes.setChangeLogParameter("bool_type", "boolean");
                changes.setChangeLogParameter("ts_type", "timestamp with time zone");
                changes.update();
            }
        }
    }

    @Test
    void migratesHistoricalRecordAndPersistsUnforecastDose() throws Exception {
        String url = System.getenv("HEALTHCORE_TEST_POSTGRES_URL");
        if (url == null) {
            try (var postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
                postgres.start();
                verify(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            }
        } else {
            verify(url, System.getenv("HEALTHCORE_TEST_POSTGRES_USER"), System.getenv("HEALTHCORE_TEST_POSTGRES_PASSWORD"));
        }
    }

    private void verify(String url, String user, String password) throws Exception {
        String schema = "vaccine_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection admin = DriverManager.getConnection(url, user, password); var ddl = admin.createStatement()) {
            ddl.execute("create schema " + schema);
            try {
                String scoped = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
                migrate(scoped, user, password, "001-public-health.xml");
                UUID historical = UUID.randomUUID();
                try (var conn = DriverManager.getConnection(scoped, user, password);
                     var insert = conn.prepareStatement("insert into hc_immunization_records "
                             + "(id,facility_id,patient_id,cvx_code,vaccine_name,dose_number,batch_lot,administered_at,next_due_date)"
                             + " values (?, ?, ?, 'TEST', 'Synthetic', 1, 'LOT', now(), date '2021-01-15')")) {
                    insert.setObject(1, historical);
                    insert.setObject(2, UUID.randomUUID());
                    insert.setObject(3, UUID.randomUUID());
                    assertEquals(1, insert.executeUpdate());
                }
                migrate(scoped, user, password, "004-immunization-forecast.xml");
                verifyPersistedRecords(scoped, user, password, historical);
            } finally {
                ddl.execute("drop schema " + schema + " cascade");
            }
        }
    }

    private void verifyPersistedRecords(String url, String user, String password, UUID historical) {
        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.url", url)
                .applySetting("hibernate.connection.username", user)
                .applySetting("hibernate.connection.password", password == null ? "" : password)
                .build();
        try (var factory = new MetadataSources(registry).addAnnotatedClass(ImmunizationRecordEntity.class)
                .buildMetadata().buildSessionFactory()) {
            UUID id;
            try (var session = factory.openSession()) {
                session.beginTransaction();
                var repo = new JpaRepositoryFactory(session).getRepository(PublicHealthService.ImmunizationRepository.class);
                var service = new PublicHealthService(null, null, null, repo, null, null, null, null, null);
                var dose = new ImmunizationRecordEntity();
                dose.setFacilityId(UUID.randomUUID());
                dose.setPatientId(UUID.randomUUID());
                dose.setCvxCode("TEST");
                dose.setVaccineName("Synthetic");
                dose.setBatchLot("LOT");
                dose.setDoseNumber(1);
                dose.setAdministeredAt(Instant.parse("2020-01-01T11:00:00Z"));
                id = service.recordImmunization(dose).getId();
                session.getTransaction().commit();
            }
            try (var reader = factory.openSession()) {
                var historicalDose = reader.find(ImmunizationRecordEntity.class, historical);
                assertEquals("LEGACY_UNVERIFIED", historicalDose.getForecastStatus());
                assertEquals("2021-01-15", historicalDose.getNextDueDate().toString());
                var repo = new JpaRepositoryFactory(reader).getRepository(PublicHealthService.ImmunizationRepository.class);
                var service = new PublicHealthService(null, null, null, repo, null, null, null, null, null);
                assertThrows(org.springframework.web.server.ResponseStatusException.class,
                        () -> service.recordImmunization(historicalDose));
                assertEquals("LEGACY_UNVERIFIED", historicalDose.getForecastStatus());
                var newDose = reader.find(ImmunizationRecordEntity.class, id);
                assertNull(newDose.getNextDueDate());
                assertEquals("REVIEW_REQUIRED", newDose.getForecastStatus());
                assertEquals(Instant.parse("2020-01-01T11:00:00Z"), newDose.getAdministeredAt());
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}
