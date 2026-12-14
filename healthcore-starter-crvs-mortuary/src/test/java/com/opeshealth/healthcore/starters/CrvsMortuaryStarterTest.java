package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.service.HospitalOpsService;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.CrvsRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.CrvsMortuaryStarter.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CrvsMortuaryStarterTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final HospitalOpsService ops = mock(HospitalOpsService.class);
    private final CrvsRepository repo = mock(CrvsRepository.class);
    private final CrvsAndMortuaryChainOfCustodyService service =
            new CrvsAndMortuaryChainOfCustodyService(ops, repo);

    @BeforeEach void scope() { FacilityContext.setFacilityId(facility); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private WhoMccdDeathRegistrationRequest draft(UUID scope, String a, String b, String c, String bay) {
        return new WhoMccdDeathRegistrationRequest(scope, patient, a, b, c, "synthetic-clinician", bay);
    }

    @Test
    void retainsAllSubmittedCauseLinesButDoesNotIssueCertificate() {
        var request = draft(facility, " i46.9 ", "J18.9", "E11.9", "BAY-M04");
        var screened = service.screenDeathDraft(request);
        assertEquals(facility, screened.facilityId());
        assertEquals(patient, screened.patientId());
        assertEquals("I46.9", screened.immediateCauseLine1aIcd10());
        assertEquals("J18.9", screened.antecedentCauseLine1bIcd10());
        assertEquals("E11.9", screened.underlyingCauseLine1cIcd10());
        assertEquals("synthetic-clinician", screened.certifyingPractitionerId());
        assertEquals("BAY-M04", screened.mortuaryBayTag());
        assertThrows(AccessDeniedException.class, () -> service.validateAndRegisterWhoMccdDeath(request));
        verifyNoInteractions(ops, repo);
    }

    @Test
    void rejectsMissingOrForeignFacilityWithoutPersistence() {
        assertThrows(AccessDeniedException.class, () -> service.screenDeathDraft(draft(null, "E11.9", null, null, null)));
        assertThrows(AccessDeniedException.class, () -> service.screenDeathDraft(draft(UUID.randomUUID(), "E11.9", null, null, null)));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.validateAndRegisterWhoMccdDeath(draft(facility, "E11.9", null, null, null)));
        verifyNoInteractions(ops, repo);
    }

    @Test
    void rejectsInvalidOrIncompleteCauseLinesWithoutInventingEvidence() {
        assertThrows(IllegalArgumentException.class, () -> service.screenDeathDraft(draft(facility, "R99", null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> service.screenDeathDraft(draft(facility, "E11.9", null, "J18.9", null)));
        assertThrows(IllegalArgumentException.class, () -> service.screenDeathDraft(draft(facility, "bad-code", null, null, null)));
        var screened = service.screenDeathDraft(draft(facility, "E11.9", null, null, null));
        assertNull(screened.antecedentCauseLine1bIcd10());
        assertNull(screened.underlyingCauseLine1cIcd10());
        assertNull(screened.mortuaryBayTag());
        verifyNoInteractions(ops, repo);
    }

    @Test
    void deniesBothSameAndDistinctUnverifiedCustodiansWithoutReadingOrWritingRecords() {
        UUID record = UUID.randomUUID();
        assertThrows(AccessDeniedException.class, () -> service.verifyAndReleaseMortuaryCustody(
                new MortuaryChainOfCustodyReleaseRequest(record, "synthetic-1", "synthetic-1", "Synthetic Kin", "SYNTHETIC-ID")));
        assertThrows(AccessDeniedException.class, () -> service.verifyAndReleaseMortuaryCustody(
                new MortuaryChainOfCustodyReleaseRequest(record, "synthetic-1", "synthetic-2", "Synthetic Kin", "SYNTHETIC-ID")));
        verifyNoInteractions(ops, repo);
    }
}
