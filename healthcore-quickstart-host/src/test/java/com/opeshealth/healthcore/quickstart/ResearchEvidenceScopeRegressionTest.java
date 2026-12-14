package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.ClinicalResearchOmopService;
import com.opeshealth.healthcore.quickstart.service.ClinicalResearchOmopService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ResearchEvidenceScopeRegressionTest {
    private final ClinicalResearchOmopService service = new ClinicalResearchOmopService();
    private final UUID owner = UUID.randomUUID(), foreign = UUID.randomUUID(), patient = UUID.randomUUID();
    private static final String STUDY = "SYNTHETIC-STUDY";

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void cleanup() { FacilityContext.clear(); }

    private ResearchStudyProtocol protocol() {
        return new ResearchStudyProtocol(STUDY, "Synthetic study", "SYNTHETIC-ONLY", 18, 100,
                Set.of("I10"), Set.of(), true);
    }

    private ResearchEConsentRequest consent(UUID facility, String signature) {
        return new ResearchEConsentRequest(facility, patient, STUDY, true, false, signature);
    }

    private List<CandidateResearchPatient> candidates() {
        return List.of(new CandidateResearchPatient(patient, 42, "female", Set.of("I10"),
                null, LocalDate.of(2026, 1, 1)));
    }

    @Test void scopeCannotBeEstablishedByCallerAndNoApprovalIsSeeded() {
        assertThrows(AccessDeniedException.class, service::listStudyProtocols);
        assertThrows(AccessDeniedException.class, () -> service.registerStudyProtocol(protocol()));
        assertThrows(AccessDeniedException.class, () -> service.signResearchEConsent(consent(owner, "synthetic")));
        FacilityContext.setFacilityId(owner);
        assertTrue(service.listStudyProtocols().isEmpty());
        service.registerStudyProtocol(protocol());
        assertThrows(AccessDeniedException.class, () -> service.signResearchEConsent(consent(foreign, "synthetic")));
        assertThrows(IllegalStateException.class, () -> service.registerStudyProtocol(protocol()));
    }

    @Test void consentAndStudiesAreIsolatedEvenForIdenticalPatientAndStudyIds() {
        FacilityContext.setFacilityId(owner);
        service.registerStudyProtocol(protocol());
        service.signResearchEConsent(consent(null, "synthetic-owner"));
        assertEquals(1, service.screenTrialEligibility(STUDY, candidates()).eligibleConsentedCount());
        FacilityContext.setFacilityId(foreign);
        assertTrue(service.listStudyProtocols().isEmpty());
        assertThrows(NoSuchElementException.class, () -> service.screenTrialEligibility(STUDY, candidates()));
        service.registerStudyProtocol(protocol());
        assertEquals(0, service.screenTrialEligibility(STUDY, candidates()).eligibleConsentedCount());
        assertEquals(0, service.exportDeidentifiedOmopCdmV54(STUDY, candidates()).consentedSubjectsExported());
        assertThrows(NoSuchElementException.class, () -> service.withdrawResearchEConsent(STUDY, patient));
        service.signResearchEConsent(consent(null, "synthetic-foreign"));
        service.withdrawResearchEConsent(STUDY, patient);
        FacilityContext.setFacilityId(owner);
        assertEquals(1, service.exportDeidentifiedOmopCdmV54(STUDY, candidates()).consentedSubjectsExported());
    }

    @Test void explicitSignatureRequiredAndWithdrawalReplayPreservesTimestamp() {
        FacilityContext.setFacilityId(owner);
        service.registerStudyProtocol(protocol());
        assertThrows(IllegalArgumentException.class, () -> service.signResearchEConsent(consent(null, null)));
        assertThrows(IllegalArgumentException.class, () -> service.signResearchEConsent(consent(null, " ")));
        assertEquals(0, service.screenTrialEligibility(STUDY, candidates()).eligibleConsentedCount());
        service.signResearchEConsent(consent(null, "synthetic"));
        var preview = service.exportDeidentifiedOmopCdmV54(STUDY, candidates());
        assertEquals("UNVERIFIED_PSEUDONYMIZED_PREVIEW", preview.deidentificationStandard());
        assertEquals(1, preview.consentedSubjectsExported());
        var withdrawn = service.withdrawResearchEConsent(STUDY, patient);
        assertEquals(withdrawn, service.withdrawResearchEConsent(STUDY, patient));
        assertEquals(0, service.exportDeidentifiedOmopCdmV54(STUDY, candidates()).consentedSubjectsExported());
    }
}
