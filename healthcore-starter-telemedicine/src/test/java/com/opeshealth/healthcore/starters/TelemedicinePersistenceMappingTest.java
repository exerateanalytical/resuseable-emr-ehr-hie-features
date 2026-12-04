package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.TelemedicineSessionEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.TelemedicineRepository;
import com.opeshealth.healthcore.starters.TelemedicineStarter.NetworkTelemetryUpdate;
import com.opeshealth.healthcore.starters.TelemedicineStarter.TelemedicineProvisionRequest;
import com.opeshealth.healthcore.starters.TelemedicineStarter.TelemedicineVirtualCareService;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TelemedicinePersistenceMappingTest {
    @Test
    void provisionMapsClinicianSignalingTokenAndAudioModeToEntity() {
        var repo = mock(TelemedicineRepository.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var service = new TelemedicineVirtualCareService(repo);
        UUID facility = UUID.randomUUID();
        UUID patient = UUID.randomUUID();

        TelemedicineSessionEntity saved = service.provisionVirtualSession(
                new TelemedicineProvisionRequest(facility, patient, " synthetic-clinician ", 128));

        assertEquals(facility, saved.getFacilityId());
        assertEquals(patient, saved.getPatientId());
        assertEquals("synthetic-clinician", saved.getClinicianId());
        assertTrue(saved.isLowBandwidthAudioMode());
        assertNotNull(saved.getSignalingRoomToken());
        assertFalse(saved.getSignalingRoomToken().isBlank());
        verify(repo).save(saved);
    }

    @Test
    void adaptationPersistsAudioModeAndReturnsExistingSignalingToken() {
        var repo = mock(TelemedicineRepository.class);
        var session = new TelemedicineSessionEntity();
        session.setSignalingRoomToken("synthetic-room-reference");
        session.setStatus("ACTIVE_WEBRTC_VIDEO");
        when(repo.findById(session.getId())).thenReturn(Optional.of(session));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var service = new TelemedicineVirtualCareService(repo);

        var low = service.evaluateAndAdaptBandwidth(session.getId(),
                new NetworkTelemetryUpdate(128, 0.0, 100));
        assertTrue(session.isLowBandwidthAudioMode());
        assertTrue(low.lowBandwidth3gFallbackActive());
        assertEquals(session.getSignalingRoomToken(), low.roomToken());
        assertEquals(session.getStatus(), low.adaptedTransportMode());

        var restored = service.evaluateAndAdaptBandwidth(session.getId(),
                new NetworkTelemetryUpdate(1000, 0.0, 100));
        assertFalse(session.isLowBandwidthAudioMode());
        assertFalse(restored.lowBandwidth3gFallbackActive());
        assertEquals(low.roomToken(), restored.roomToken());
        assertEquals(session.getStatus(), restored.adaptedTransportMode());
        verify(repo, times(2)).save(session);
    }
}
