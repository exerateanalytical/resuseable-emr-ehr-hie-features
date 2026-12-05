package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.TelemedicineSessionEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.TelemedicineRepository;
import com.opeshealth.healthcore.starters.TelemedicineStarter.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TelemedicineStarterTest {
    @AfterEach
    void clearScope() { FacilityContext.clear(); }


    @Test
    void allTransportModesFitPersistedStatusColumn() throws Exception {
        int capacity = TelemedicineSessionEntity.class.getDeclaredField("status")
                .getAnnotation(jakarta.persistence.Column.class).length();
        var repo = mock(TelemedicineRepository.class);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        var service = new TelemedicineVirtualCareService(repo);
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        var session = service.provisionVirtualSession(
                new TelemedicineProvisionRequest(facility, UUID.randomUUID(), "synthetic-clinician", 1000));
        assertTrue(session.getStatus().length() <= capacity);
        when(repo.findByIdAndFacilityId(session.getId(), facility)).thenReturn(Optional.of(session));
        int[] bandwidths = {40, 128, 500, 1200};
        String[] expected = {"ASYNC_STORE_AND_FORWARD_2G", "ACTIVE_3G_AUDIO_FALLBACK",
                "ACTIVE_SD_ADAPTIVE_VIDEO", "ACTIVE_HD_WEBRTC_VIDEO"};
        for (int i = 0; i < bandwidths.length; i++) {
            var decision = service.evaluateAndAdaptBandwidth(session.getId(),
                    new NetworkTelemetryUpdate(bandwidths[i], 0.0, 100));
            assertEquals(expected[i], decision.adaptedTransportMode());
            assertEquals(expected[i], session.getStatus());
            assertTrue(session.getStatus().length() <= capacity, "Transport state exceeds mapped column");
        }
        verify(repo, times(5)).save(session);
    }

    @Test
    void provisionsSessionAndDowngradesToAudioOrStoreAndForwardOnLowBandwidth() {
        TelemedicineRepository repo = mock(TelemedicineRepository.class);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        TelemedicineVirtualCareService service = new TelemedicineVirtualCareService(repo);

        UUID facilityId = UUID.randomUUID();
        FacilityContext.setFacilityId(facilityId);
        UUID patientId = UUID.randomUUID();
        TelemedicineSessionEntity session = service.provisionVirtualSession(
                new TelemedicineProvisionRequest(facilityId, patientId, "dr.tele", 1200));
        assertEquals(facilityId, session.getFacilityId());
        assertEquals(patientId, session.getPatientId());
        assertEquals("dr.tele", session.getClinicianId());
        assertNotNull(session.getSignalingRoomToken());
        assertTrue(session.getSignalingRoomToken().matches("OPES-RTC-[0-9A-F]{24}"));
        assertFalse(session.isLowBandwidthAudioMode());
        assertEquals("ACTIVE_WEBRTC_VIDEO", session.getStatus());
        String roomReference = session.getSignalingRoomToken();
        when(repo.findByIdAndFacilityId(session.getId(), facilityId)).thenReturn(Optional.of(session));

        AdaptiveBandwidthDecision degraded = service.evaluateAndAdaptBandwidth(
                session.getId(), new NetworkTelemetryUpdate(40, 12.0, 950));
        assertEquals(session.getId(), degraded.sessionId());
        assertEquals("ACTIVE_WEBRTC_VIDEO", degraded.previousMode());
        assertEquals("ASYNC_STORE_AND_FORWARD_2G", degraded.adaptedTransportMode());
        assertTrue(degraded.lowBandwidth3gFallbackActive());
        assertEquals(degraded.adaptedTransportMode(), session.getStatus());
        assertTrue(session.isLowBandwidthAudioMode());
        assertEquals(roomReference, degraded.roomToken());

        AdaptiveBandwidthDecision recovered = service.evaluateAndAdaptBandwidth(
                session.getId(), new NetworkTelemetryUpdate(1200, 0.5, 100));
        assertEquals("ASYNC_STORE_AND_FORWARD_2G", recovered.previousMode());
        assertEquals("ACTIVE_HD_WEBRTC_VIDEO", recovered.adaptedTransportMode());
        assertFalse(recovered.lowBandwidth3gFallbackActive());
        assertFalse(session.isLowBandwidthAudioMode());
        assertEquals(recovered.adaptedTransportMode(), session.getStatus());
        assertEquals(roomReference, recovered.roomToken());
        verify(repo, times(3)).save(session);
    }
}
