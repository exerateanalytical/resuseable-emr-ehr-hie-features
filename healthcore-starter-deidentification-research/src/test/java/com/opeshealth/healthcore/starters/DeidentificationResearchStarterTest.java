package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.DeidentificationResearchStarter.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.crypto.spec.SecretKeySpec;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeidentificationResearchStarterTest {
    private final UUID facility = UUID.randomUUID();
    private final String study = "SYNTHETIC-STUDY";
    private final HospitalOpsService ops = mock(HospitalOpsService.class);
    private final ResearchCohortAuthority authority = mock(ResearchCohortAuthority.class);
    private final HipaaSafeHarborDeidentificationService service =
            new HipaaSafeHarborDeidentificationService(ops, authority);
    private final SecretKeySpec key = new SecretKeySpec(new byte[32], "HmacSHA256");
    private final int year = LocalDate.now(ZoneId.of("Africa/Douala")).getYear();

    @BeforeEach
    void scope() {
        FacilityContext.setFacilityId(facility);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "synthetic-researcher", "unused", List.of(new SimpleGrantedAuthority("PERM_research:export"))));
    }

    @AfterEach
    void cleanup() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    private SafeHarborCohortExportRequest request(String protocol) {
        return new SafeHarborCohortExportRequest(protocol, null, 5, List.of());
    }

    private ClinicalResearchSourceRow row(int age, String gender) {
        return new ClinicalResearchSourceRow(UUID.randomUUID(), year - age, gender,
                "SYNTHETIC-POSTCODE", "E11.9", "SYNTHETIC PRIVATE NOTE");
    }

    private void approve(String protocol, List<ClinicalResearchSourceRow> rows) {
        when(authority.authorizeAndLoad(any(), eq(facility), eq(protocol)))
                .thenReturn(new AuthorizedCohort(facility, protocol, rows, key));
    }

    @Test
    void enforcesMinimumKAndAgeTopCodingWithoutReleasingNotesOrGeography() {
        List<ClinicalResearchSourceRow> rows = new ArrayList<>();
        for (int i = 0; i < 5; i++) rows.add(row(90 + i, "F"));
        rows.add(row(40, "M"));
        approve(study, rows);
        SafeHarborCohortExportResult result = service.exportSafeHarborCohort(request(study));
        assertTrue(result.kAnonymitySatisfied());
        assertEquals(5, result.exportedRecordCount());
        assertEquals(1, result.suppressedForKAnonymityCount());
        assertEquals(5, result.achievedMinEquivalenceClassSize());
        assertEquals(6, result.inputRecordCount());
        assertEquals(5, result.cohort().stream().map(DeidentifiedResearchRecord::researchSubjectHash).distinct().count());
        for (DeidentifiedResearchRecord record : result.cohort()) {
            assertEquals("90+", record.ageBracketOrYear());
            assertEquals("SUPPRESSED", record.region3DigitPrefix());
            assertEquals("", record.diagnosisIcd10());
            assertEquals("", record.scrubbedClinicalSummary());
            assertTrue(record.researchSubjectHash().matches("[0-9a-f]{64}"));
        }
        assertEquals(result.cohort(), service.exportSafeHarborCohort(request(study)).cohort());
        approve("SECOND-STUDY", rows);
        assertNotEquals(result.cohort().getFirst().researchSubjectHash(),
                service.exportSafeHarborCohort(request("SECOND-STUDY")).cohort().getFirst().researchSubjectHash());
        verifyNoInteractions(ops);
    }

    @Test
    void rejectsMissingAuthorityAuthenticationAndFacilityBeforeCohortLoad() {
        assertThrows(AccessDeniedException.class, () ->
                new HipaaSafeHarborDeidentificationService(ops).exportSafeHarborCohort(request(study)));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.exportSafeHarborCohort(request(study)));
        FacilityContext.setFacilityId(facility);
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class, () -> service.exportSafeHarborCohort(request(study)));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "synthetic-no-permission", "unused", List.of(new SimpleGrantedAuthority("OTHER"))));
        assertThrows(AccessDeniedException.class, () -> service.exportSafeHarborCohort(request(study)));
        verifyNoInteractions(authority, ops);
    }

    @Test
    void rejectsCallerRowsSaltLowKAndMissingStudyBeforeCohortLoad() {
        for (SafeHarborCohortExportRequest invalid : List.of(
                new SafeHarborCohortExportRequest(study, null, 1, List.of()),
                new SafeHarborCohortExportRequest(study, null, 3, List.of()),
                new SafeHarborCohortExportRequest(study, "caller-key", 5, List.of()),
                new SafeHarborCohortExportRequest(study, null, 5, List.of(row(40, "F"))),
                new SafeHarborCohortExportRequest(null, null, 5, List.of()))) {
            assertThrows(AccessDeniedException.class, () -> service.exportSafeHarborCohort(invalid));
        }
        verifyNoInteractions(authority, ops);
    }

    @Test
    void rejectsMissingApprovalWrongScopeAndWeakKey() {
        assertThrows(AccessDeniedException.class, () -> service.exportSafeHarborCohort(request(study)));
        when(authority.authorizeAndLoad(any(), eq(facility), eq(study))).thenReturn(
                new AuthorizedCohort(UUID.randomUUID(), study, List.of(), key),
                new AuthorizedCohort(facility, "OTHER", List.of(), key),
                new AuthorizedCohort(facility, study, List.of(), new SecretKeySpec(new byte[8], "HmacSHA256")));
        for (int i = 0; i < 3; i++) {
            assertThrows(AccessDeniedException.class, () -> service.exportSafeHarborCohort(request(study)));
        }
    }

    @Test
    void rejectsDuplicateSubjectsAndSuppressesSmallDistinctCohorts() {
        ClinicalResearchSourceRow duplicate = row(40, "F");
        approve(study, Collections.nCopies(5, duplicate));
        assertThrows(AccessDeniedException.class, () -> service.exportSafeHarborCohort(request(study)));
        approve(study, List.of(row(40, "F"), row(40, "F"), row(40, "F"), row(40, "F")));
        SafeHarborCohortExportResult result = service.exportSafeHarborCohort(request(study));
        assertFalse(result.kAnonymitySatisfied());
        assertEquals(0, result.exportedRecordCount());
        assertEquals(4, result.suppressedForKAnonymityCount());
        assertEquals(0, result.achievedMinEquivalenceClassSize());
        assertTrue(result.cohort().isEmpty());
    }
}
