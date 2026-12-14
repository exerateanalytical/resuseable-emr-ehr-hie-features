package com.opeshealth.healthcore.quickstart.config;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import static com.opeshealth.healthcore.quickstart.config.FlywayMultiDbMigrationConfiguration.RdbmsDialect.*;
import static com.opeshealth.healthcore.quickstart.config.FlywayMultiDbMigrationConfiguration.resolveDialect;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FlywayDialectSafetyRegressionTest {
    @Test
    void recognizesSupportedJdbcPrefixesWithoutInspectingConnectionParameters() {
        assertEquals(POSTGRESQL, resolveDialect("jdbc:postgresql://localhost/synthetic?applicationName=mysql"));
        assertEquals(MYSQL, resolveDialect("jdbc:mysql://localhost/postgresql"));
        assertEquals(SQLSERVER, resolveDialect("jdbc:sqlserver://localhost;databaseName=postgresql"));
        assertEquals(MYSQL, resolveDialect("MariaDB"));
        assertEquals(SQLSERVER, resolveDialect("Microsoft SQL Server"));
    }

    @Test
    void rejectsUnknownDialectWithoutDisclosingConnectionParameters() {
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> resolveDialect("jdbc:unsupported://localhost/postgresql?marker=synthetic-private-marker"));
        assertFalse(error.getMessage().contains("synthetic-private-marker"));
        assertThrows(IllegalArgumentException.class, () -> resolveDialect(" "));
    }

    @Test
    void missingMetadataDoesNotSelectPostgres() throws SQLException {
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(source.getConnection()).thenReturn(connection);
        assertThrows(IllegalStateException.class, () -> resolveDialect(source));
        verify(connection).close();
    }

    @Test
    void blankMetadataDoesNotSelectPostgres() throws SQLException {
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getURL()).thenReturn(" ");
        when(metadata.getDatabaseProductName()).thenReturn("");
        assertThrows(IllegalStateException.class, () -> resolveDialect(source));
        verify(connection).close();
    }

    @Test
    void metadataFailureIsSanitizedAndDoesNotSelectPostgres() throws SQLException {
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenThrow(new SQLException("synthetic-private-marker"));
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> resolveDialect(source));
        assertFalse(error.getMessage().contains("synthetic-private-marker"));
        assertNull(error.getCause());
    }

    @Test
    void productNameIsUsedWhenJdbcUrlUnavailable() throws SQLException {
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("Microsoft SQL Server");
        assertEquals(SQLSERVER, resolveDialect(source));
        verify(connection).close();
    }
}
