package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.ObservationService;
import com.opeshealth.healthcore.quickstart.service.RemotePatientMonitoringService;
import com.opeshealth.healthcore.quickstart.service.RemotePatientMonitoringService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RpmEvidenceScopeRegressionTest {
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final UUID patient = UUID.randomUUID();
    private final ObservationService observations = mock(ObservationService.class);
    private final RemotePatientMonitoringService service = new RemotePatientMonitoringService(observations);

    @AfterEach
    void cleanup() { FacilityContext.clear(); }

    private WearableDeviceRegistrationRequest device(UUID facility) {
        return new WearableDeviceRegistrationRequest(facility, patient, "SYNTHETIC-RPM", "PATCH", "TEST", false);
    }

    private RpmVitalTelemetryPacket packet(UUID facility, UUID patientId, UUID deviceId,
                                          ConsciousnessAcvpu consciousness, double temp, boolean scale2) {
        return new RpmVitalTelemetryPacket(facility, patientId, null, deviceId,
                18, 97, false, scale2, 120, 80, 75, consciousness, temp);
    }

    @Test
    void registrationAndListingRequireInstitutionalScope() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.registerWearableDevice(device(a)));
        assertThrows(AccessDeniedException.class, () -> service.listPatientDevices(patient));
        assertThrows(AccessDeniedException.class, () -> service.getPatientAssessments(patient));
        FacilityContext.setFacilityId(a);
        assertThrows(AccessDeniedException.class, () -> service.registerWearableDevice(device(b)));
        assertEquals(a, service.registerWearableDevice(device(null)).facilityId());
        assertEquals(1, service.listPatientDevices(null).size());
        FacilityContext.setFacilityId(b);
        assertTrue(service.listPatientDevices(null).isEmpty());
        assertTrue(service.listPatientDevices(patient).isEmpty());
        verifyNoInteractions(observations);
    }

    @Test
    void telemetryCannotUseForeignUnknownOrWrongPatientDevice() {
        FacilityContext.setFacilityId(a);
        UUID id = service.registerWearableDevice(device(null)).deviceId();
        assertThrows(AccessDeniedException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, UUID.randomUUID(), id, ConsciousnessAcvpu.ALERT, 37, false)));
        assertThrows(AccessDeniedException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, patient, UUID.randomUUID(), ConsciousnessAcvpu.ALERT, 37, false)));
        assertThrows(AccessDeniedException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, patient, null, ConsciousnessAcvpu.ALERT, 37, false)));
        FacilityContext.setFacilityId(b);
        assertThrows(AccessDeniedException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(null, patient, id, ConsciousnessAcvpu.ALERT, 37, false)));
        assertThrows(AccessDeniedException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, patient, id, ConsciousnessAcvpu.ALERT, 37, false)));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, patient, id, ConsciousnessAcvpu.ALERT, 37, false)));
        verifyNoInteractions(observations);
    }

    @Test
    void incompleteOrConflictingClinicalEvidenceCannotPersistObservations() {
        FacilityContext.setFacilityId(a);
        UUID id = service.registerWearableDevice(device(null)).deviceId();
        assertThrows(IllegalArgumentException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, patient, id, null, 37, false)));
        assertThrows(IllegalArgumentException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, patient, id, ConsciousnessAcvpu.ALERT, Double.NaN, false)));
        assertThrows(IllegalArgumentException.class, () -> service.ingestTelemetryAndEvaluateScores(
                packet(a, patient, id, ConsciousnessAcvpu.ALERT, 37, true)));
        assertTrue(service.getPatientAssessments(patient).isEmpty());
        verifyNoInteractions(observations);
    }
}
