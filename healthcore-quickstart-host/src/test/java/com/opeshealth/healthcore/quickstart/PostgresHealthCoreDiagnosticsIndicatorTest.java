package com.opeshealth.healthcore.quickstart;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PostgresHealthCoreDiagnosticsIndicatorTest {
    private static final String DEAD_LETTER =
            "SELECT COUNT(*) FROM hc_outbox_events WHERE status = 'DEAD_LETTER'";
    private static final String DHIS2 =
            "SELECT COUNT(*) FROM hc_dhis2_sync_logs WHERE status = 'FAILED'";

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DataSource dataSource = mock(DataSource.class);
    private final PostgresHealthCoreDiagnosticsIndicator indicator =
            new PostgresHealthCoreDiagnosticsIndicator(jdbc);

    @BeforeEach
    void healthyDatabase() throws SQLException {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(jdbc.getDataSource()).thenReturn(dataSource);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
        when(metadata.getDatabaseProductVersion()).thenReturn("synthetic");
        when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(0L);
    }

    @Test
    void validZeroCountsAreHealthy() {
        Health health = indicator.health();
        assertEquals(Status.UP, health.getStatus());
        assertEquals(0L, health.getDetails().get("dhis2FailedCount"));
    }

    @Test
    void failedCountCannotReportHealthy() {
        when(jdbc.queryForObject(DHIS2, Long.class))
                .thenThrow(new DataAccessResourceFailureException("synthetic failure"));
        Health health = indicator.health();
        assertEquals(Status.DOWN, health.getStatus());
        assertEquals(-1L, health.getDetails().get("dhis2FailedCount"));
    }

    @Test
    void nullCountCannotBecomeZero() {
        when(jdbc.queryForObject(DHIS2, Long.class)).thenReturn(null);
        Health health = indicator.health();
        assertEquals(Status.DOWN, health.getStatus());
        assertEquals(-1L, health.getDetails().get("dhis2FailedCount"));
    }

    @Test
    void unavailableConnectionCannotReportHealthy() throws SQLException {
        when(dataSource.getConnection()).thenThrow(new SQLException("synthetic failure"));
        Health health = indicator.health();
        assertEquals(Status.DOWN, health.getStatus());
        assertEquals("UNAVAILABLE", health.getDetails().get("databaseEngine"));
    }

    @Test
    void missingDataSourceCannotReportHealthy() {
        when(jdbc.getDataSource()).thenReturn(null);
        assertEquals(Status.DOWN, indicator.health().getStatus());
    }

    @Test
    void existingDeadLetterThresholdIsPreserved() {
        when(jdbc.queryForObject(DEAD_LETTER, Long.class)).thenReturn(25L, 26L);
        assertEquals(Status.UP, indicator.health().getStatus());
        assertEquals(Status.DOWN, indicator.health().getStatus());
    }
}
