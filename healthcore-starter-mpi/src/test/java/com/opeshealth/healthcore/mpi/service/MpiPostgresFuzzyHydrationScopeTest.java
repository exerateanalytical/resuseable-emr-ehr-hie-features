package com.opeshealth.healthcore.mpi.service;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MpiPostgresFuzzyHydrationScopeTest {
    private final UUID facility = UUID.randomUUID();
    private final MpiCommandService.PatientRepository repo = mock(MpiCommandService.PatientRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MpiCommandService service = new MpiCommandService(repo, null, null, null, null, null, null, jdbc);

    private Optional<UUID> previousFacility;

    @BeforeEach
    void isolateFacilityContext() {
        previousFacility = FacilityContext.getFacilityId();
        FacilityContext.clear();
    }

    @AfterEach
    void restoreFacilityContext() {
        previousFacility.ifPresentOrElse(FacilityContext::setFacilityId, FacilityContext::clear);
    }

    private void postgres() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        when(jdbc.getDataSource()).thenReturn(ds);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
    }

    private PatientAggregateEntity patient(UUID owner, boolean active, boolean golden) {
        PatientAggregateEntity p = new PatientAggregateEntity();
        p.setId(UUID.randomUUID());
        p.setFacilityId(owner);
        p.setActive(active);
        p.setGoldenRecord(golden);
        return p;
    }

    private void selected(List<UUID> ids, int limit) {
        when(jdbc.queryForList(anyString(), eq(UUID.class), eq(facility),
                eq("Synthetic"), eq("Synthetic"), eq("%Synthetic%"),
                eq("%Synthetic%"), eq("%Synthetic%"), eq("Synthetic"), eq("Synthetic"), eq(limit)))
                .thenReturn(ids);
    }

    @Test
    void hydrationRechecksScopeAndEligibilityAndRetainsSqlRank() throws Exception {
        FacilityContext.setFacilityId(facility);
        postgres();
        var first = patient(facility, true, true);
        var second = patient(facility, true, true);
        var foreign = patient(UUID.randomUUID(), true, true);
        var inactive = patient(facility, false, true);
        var merged = patient(facility, true, false);
        var unexpected = patient(facility, true, true);
        var ids = List.of(first.getId(), foreign.getId(), inactive.getId(), merged.getId(),
                UUID.randomUUID(), second.getId());
        selected(ids, 6);
        when(repo.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(facility, ids))
                .thenReturn(List.of(second, foreign, unexpected, inactive, merged, first));

        assertEquals(List.of(first, second), service.findByFacilityAndFuzzyName(facility, "Synthetic", 6));
        verify(repo).findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(facility, ids);
        verifyNoMoreInteractions(repo);
    }

    @Test
    void postgresSubstringPredicatesTreatUserWildcardsLiterally() throws Exception {
        FacilityContext.setFacilityId(facility);
        postgres();
        String query = "Synthetic%_!\\";
        String escapedPattern = "%Synthetic!%!_!!\\%";
        when(jdbc.queryForList(anyString(), eq(UUID.class), eq(facility),
                eq(query), eq(query), eq(escapedPattern), eq(escapedPattern),
                eq(escapedPattern), eq(query), eq(query), eq(6)))
                .thenReturn(List.of());

        assertTrue(service.findByFacilityAndFuzzyName(facility, query, 6).isEmpty());
        verify(jdbc).queryForList(argThat(sql -> sql.contains("mrn ILIKE ? ESCAPE '!'")
                        && sql.contains("lower(family_name) LIKE lower(?) ESCAPE '!'")
                        && sql.contains("lower(given_name) LIKE lower(?) ESCAPE '!'")
                        && sql.contains("WHERE facility_id = ?")
                        && sql.contains("LIMIT ?")),
                eq(UUID.class), eq(facility), eq(query), eq(query), eq(escapedPattern),
                eq(escapedPattern), eq(escapedPattern), eq(query), eq(query), eq(6));
        verifyNoInteractions(repo);
    }

    @Test
    void emptySqlSelectionDoesNotHydrateOrFallBack() throws Exception {
        FacilityContext.setFacilityId(facility);
        postgres();
        selected(List.of(), 6);
        assertTrue(service.findByFacilityAndFuzzyName(facility, "Synthetic", 6).isEmpty());
        verifyNoInteractions(repo);
    }

    @Test
    void missingFacilityRejectedBeforeAnyLookup() {
        assertThrows(SecurityException.class, () -> service.findByFacilityAndFuzzyName(null, "Synthetic", 6));
        verifyNoInteractions(repo, jdbc);
    }

    @Test
    void absentOrConflictingFacilityContextRejectedBeforeAnyLookup() {
        assertThrows(SecurityException.class, () -> service.findByFacilityAndFuzzyName(facility, "Synthetic", 6));
        FacilityContext.setFacilityId(UUID.randomUUID());
        assertThrows(SecurityException.class, () -> service.findByFacilityAndFuzzyName(facility, "Synthetic", 6));
        assertThrows(SecurityException.class, () -> service.findByFacilityAndFuzzyName(facility, " ", 6));
        verifyNoInteractions(repo, jdbc);
    }
}
