package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.BcmaMedicationSafetyService;
import com.opeshealth.healthcore.quickstart.service.BcmaMedicationSafetyService.*;
import com.opeshealth.healthcore.quickstart.service.PharmacogenomicsCdsService;
import com.opeshealth.healthcore.quickstart.service.PharmacogenomicsCdsService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MedicationEvidenceScopeRegressionTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final Instant scheduled = Instant.parse("2026-12-06T10:00:00Z");
    private final PharmacogenomicsCdsService pgx = new PharmacogenomicsCdsService();
    private final BcmaMedicationSafetyService bcma = new BcmaMedicationSafetyService();

    @BeforeEach
    void reset() { FacilityContext.clear(); }

    @AfterEach
    void cleanup() { FacilityContext.clear(); }

    private PgxAlleleRegistrationRequest genotype(UUID facility) {
        return new PgxAlleleRegistrationRequest(facility, patient, "CYP2C19", "*2/*2", null, "SYNTHETIC-LAB");
    }

    private PgxPrescriptionCheckRequest check(UUID facility) {
        return new PgxPrescriptionCheckRequest(facility, patient, "Clopidogrel", "B01AC04", "75 mg");
    }

    private EmarScheduledOrderRequest order(UUID facility, double dose, String unit) {
        return new EmarScheduledOrderRequest(facility, patient, "TEST-WB", "Synthetic medication",
                "TEST-CODE", "TEST-GTIN", dose, unit, "PO", scheduled, 60, false, "TEST-PRESCRIBER");
    }

    private BedsideBarcodeScanRequest scan(UUID orderId, double dose, String unit) {
        return new BedsideBarcodeScanRequest(orderId, patient, "TEST-WB", "TEST-GTIN",
                dose, unit, "PO", "TEST-NURSE", null, scheduled, false, null);
    }

    @Test
    void genotypeReadWriteAndEvaluationRequireActiveFacility() {
        assertThrows(AccessDeniedException.class, () -> pgx.registerPatientGenotype(genotype(owner)));
        assertThrows(AccessDeniedException.class, () -> pgx.getPatientGenotypes(patient));
        assertThrows(AccessDeniedException.class, () -> pgx.evaluateMedicationOrder(check(owner)));
        FacilityContext.setFacilityId(other);
        assertThrows(AccessDeniedException.class, () -> pgx.registerPatientGenotype(genotype(owner)));
        assertThrows(AccessDeniedException.class, () -> pgx.evaluateMedicationOrder(check(owner)));
        assertTrue(pgx.getPatientGenotypes(patient).isEmpty());
        FacilityContext.setFacilityId(owner);
        var registered = pgx.registerPatientGenotype(genotype(null));
        assertEquals(owner, registered.facilityId());
        assertTrue(pgx.evaluateMedicationOrder(check(null)).blockAdministrationWithoutOverride());
        FacilityContext.setFacilityId(other);
        assertTrue(pgx.getPatientGenotypes(patient).isEmpty());
        var otherProfile = pgx.registerPatientGenotype(genotype(null));
        assertEquals(other, otherProfile.facilityId());
        assertNotEquals(registered.profileId(), otherProfile.profileId());
        FacilityContext.setFacilityId(owner);
        assertEquals(registered.profileId(), pgx.getPatientGenotypes(patient).getFirst().profileId());
    }

    @Test
    void orderAndAdministrationHistoriesAreFacilityScoped() {
        assertThrows(AccessDeniedException.class, () -> bcma.scheduleEmarOrder(order(owner, 10, "mg")));
        assertThrows(AccessDeniedException.class, () -> bcma.listPatientScheduledOrders(null));
        assertThrows(AccessDeniedException.class, () -> bcma.listPatientAdministrations(patient));
        FacilityContext.setFacilityId(other);
        assertThrows(AccessDeniedException.class, () -> bcma.scheduleEmarOrder(order(owner, 10, "mg")));
        FacilityContext.setFacilityId(owner);
        var scheduledOrder = bcma.scheduleEmarOrder(order(null, 10, "mg"));
        assertEquals(owner, scheduledOrder.facilityId());
        var input = scan(scheduledOrder.orderId(), 10, "mg");
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> bcma.verifyAndAdministerMedication(input));
        FacilityContext.setFacilityId(other);
        assertTrue(bcma.listPatientScheduledOrders(null).isEmpty());
        assertTrue(bcma.listPatientScheduledOrders(patient).isEmpty());
        assertThrows(NoSuchElementException.class, () -> bcma.verifyAndAdministerMedication(input));
        FacilityContext.setFacilityId(owner);
        assertEquals(1, bcma.listPatientScheduledOrders(patient).size());
        var result = bcma.verifyAndAdministerMedication(input);
        assertEquals(BcmaVerificationOutcome.VERIFIED_ADMINISTERED, result.outcome());
        assertEquals(1, bcma.listPatientAdministrations(patient).size());
        FacilityContext.setFacilityId(other);
        assertTrue(bcma.listPatientAdministrations(patient).isEmpty());
    }

    @Test
    void nonfiniteDosesAndMissingUnitsCannotCreateSuccessfulEvidence() {
        FacilityContext.setFacilityId(owner);
        assertThrows(IllegalArgumentException.class, () -> bcma.scheduleEmarOrder(order(null, Double.NaN, "mg")));
        assertThrows(IllegalArgumentException.class, () -> bcma.scheduleEmarOrder(order(null, Double.POSITIVE_INFINITY, "mg")));
        assertThrows(IllegalArgumentException.class, () -> bcma.scheduleEmarOrder(order(null, 10, null)));
        assertTrue(bcma.listPatientScheduledOrders(patient).isEmpty());
        var scheduledOrder = bcma.scheduleEmarOrder(order(null, 10, "mg"));
        assertThrows(IllegalArgumentException.class, () -> bcma.verifyAndAdministerMedication(scan(scheduledOrder.orderId(), Double.NaN, "mg")));
        assertThrows(IllegalArgumentException.class, () -> bcma.verifyAndAdministerMedication(scan(scheduledOrder.orderId(), Double.POSITIVE_INFINITY, "mg")));
        assertTrue(bcma.listPatientAdministrations(patient).isEmpty());
        var blocked = bcma.verifyAndAdministerMedication(scan(scheduledOrder.orderId(), 10, null));
        assertEquals(BcmaVerificationOutcome.BLOCKED_WRONG_DOSE, blocked.outcome());
        assertFalse(blocked.fiveRightsMatrix().rightDose());
    }
}
