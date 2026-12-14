package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdentityMatchingCandidateRegressionTest {
    private static final UUID SOURCE = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID SURVIVOR = UUID.fromString("20000000-0000-4000-8000-000000000002");

    @Test
    void activeUnmergedRecordRemainsEligible() {
        assertTrue(IdentityMatchingService.isEligibleMatchCandidate(patient(true, null)));
    }

    @Test
    void inactiveRecordWithoutMergeLinkIsExcluded() {
        assertFalse(IdentityMatchingService.isEligibleMatchCandidate(patient(false, null)));
    }

    @Test
    void retiredMergeSourceIsExcludedEvenWithInconsistentActiveFlag() {
        assertFalse(IdentityMatchingService.isEligibleMatchCandidate(patient(true, SURVIVOR)));
        assertFalse(IdentityMatchingService.isEligibleMatchCandidate(patient(false, SURVIVOR)));
    }

    @Test
    void reversedLinkIsEligibleOnlyWhenRecordIsActive() {
        var record = patient(false, SURVIVOR);
        record.setSurvivingPatientId(null);
        assertFalse(IdentityMatchingService.isEligibleMatchCandidate(record));
        record.setActive(true);
        assertTrue(IdentityMatchingService.isEligibleMatchCandidate(record));
    }

    @Test
    void nullAndIdlessRecordsAreExcluded() {
        assertFalse(IdentityMatchingService.isEligibleMatchCandidate(null));
        var record = patient(true, null);
        record.setId(null);
        assertFalse(IdentityMatchingService.isEligibleMatchCandidate(record));
    }

    private static PatientAggregateEntity patient(boolean active, UUID survivor) {
        var record = new PatientAggregateEntity();
        record.setId(SOURCE);
        record.setActive(active);
        record.setSurvivingPatientId(survivor);
        return record;
    }
}
