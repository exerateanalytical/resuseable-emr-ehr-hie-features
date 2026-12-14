package com.opeshealth.healthcore.mpi.match;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FellegiSunterMissingEvidenceTest {
    private static final LocalDate DOB = LocalDate.of(1990, 1, 1);

    @Test
    void absentDemographicsDoNotContributeOrThrow() {
        var candidate = new PatientAggregateEntity();
        assertEquals(0.0, FellegiSunterMatcher.score(null, null, null, null, null, candidate), 0.0001);
    }

    @Test
    void blankAndEmptyPhoneticKeysDoNotContribute() {
        var candidate = new PatientAggregateEntity();
        candidate.setFamilyName("---");
        candidate.setGivenName(" ");
        candidate.setGender(" ");
        candidate.setPrimaryPhone(" ");
        assertEquals(0.0, FellegiSunterMatcher.score("...", " ", null, " ", " ", candidate), 0.0001);
    }

    @Test
    void missingBirthDateCannotElevateOtherwiseMatchingNames() {
        var candidate = new PatientAggregateEntity();
        candidate.setFamilyName("Synthetic");
        candidate.setGivenName("Example");
        candidate.setGender("female");
        double score = FellegiSunterMatcher.score("Synthetic", "Example", null, "female", null, candidate);
        assertEquals(0.58, score, 0.0001);
        assertEquals("NON_MATCH", FellegiSunterMatcher.classify(score));
    }

    @Test
    void populatedExactAndSameYearEvidenceRetainExistingWeights() {
        var candidate = new PatientAggregateEntity();
        candidate.setFamilyName("Synthetic");
        candidate.setGivenName("Example");
        candidate.setGender("female");
        candidate.setBirthDate(DOB);
        assertEquals(0.88, FellegiSunterMatcher.score("Synthetic", "Example", DOB, "female", null, candidate), 0.0001);
        assertEquals(0.68, FellegiSunterMatcher.score("Synthetic", "Example", DOB.plusDays(1), "female", null, candidate), 0.0001);
        assertEquals("AUTO_MATCH", FellegiSunterMatcher.classify(0.88));
        assertEquals("PROBABLE_REVIEW", FellegiSunterMatcher.classify(0.68));
    }
}
