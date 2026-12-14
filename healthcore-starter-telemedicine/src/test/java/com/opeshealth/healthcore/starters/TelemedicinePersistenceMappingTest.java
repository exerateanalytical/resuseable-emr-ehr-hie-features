package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.ops.domain.HospitalOpsEntities.TelemedicineSessionEntity;
import com.opeshealth.healthcore.ops.service.HospitalOpsService.TelemedicineRepository;
import com.opeshealth.healthcore.starters.TelemedicineStarter.NetworkTelemetryUpdate;
import com.opeshealth.healthcore.starters.TelemedicineStarter.TelemedicineProvisionRequest;
import com.opeshealth.healthcore.starters.TelemedicineStarter.TelemedicineVirtualCareService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TelemedicinePersistenceMappingTest {
    @AfterEach
    void clearScope() { FacilityContext.clear(); }

    @Test
    void provisionMapsClinicianSignalingTokenAndAudioModeToEntity() {
        var repo = mock(TelemedicineRepository.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        var service = new TelemedicineVirtualCareService(repo);
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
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
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        var session = new TelemedicineSessionEntity();
        session.setFacilityId(facility);
        session.setSignalingRoomToken("synthetic-room-reference");
        session.setStatus("ACTIVE_WEBRTC_VIDEO");
        when(repo.findByIdAndFacilityId(session.getId(), facility)).thenReturn(Optional.of(session));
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

    @Test
    void missingScopeAndMismatchedProvisionAreDeniedWithoutRepositoryAccess() {
        var repo = mock(TelemedicineRepository.class);
        var service = new TelemedicineVirtualCareService(repo);
        UUID facility = UUID.randomUUID();
        UUID patient = UUID.randomUUID();
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.provisionVirtualSession(
                new TelemedicineProvisionRequest(facility, patient, "synthetic-clinician", 128)));
        assertThrows(AccessDeniedException.class, () -> service.evaluateAndAdaptBandwidth(
                UUID.randomUUID(), new NetworkTelemetryUpdate(128, 0, 100)));
        FacilityContext.setFacilityId(facility);
        assertThrows(AccessDeniedException.class, () -> service.provisionVirtualSession(
                new TelemedicineProvisionRequest(UUID.randomUUID(), patient, "synthetic-clinician", 128)));
        verifyNoInteractions(repo);
    }

    @Test
    void crossFacilitySessionIsNotFoundAndCannotBeMutated() {
        var repo = mock(TelemedicineRepository.class);
        var service = new TelemedicineVirtualCareService(repo);
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        UUID foreignSession = UUID.randomUUID();
        when(repo.findByIdAndFacilityId(foreignSession, facility)).thenReturn(Optional.empty());
        assertThrows(java.util.NoSuchElementException.class, () -> service.evaluateAndAdaptBandwidth(
                foreignSession, new NetworkTelemetryUpdate(128, 0, 100)));
        verify(repo).findByIdAndFacilityId(foreignSession, facility);
        verify(repo, never()).findById(any());
        verify(repo, never()).save(any());
    }

    @Test
    void absentRequestedFacilityUsesActiveFacilityRatherThanSyntheticDefault() {
        var repo = mock(TelemedicineRepository.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        UUID facility = UUID.randomUUID();
        FacilityContext.setFacilityId(facility);
        var service = new TelemedicineVirtualCareService(repo);
        var saved = service.provisionVirtualSession(
                new TelemedicineProvisionRequest(null, UUID.randomUUID(), "synthetic-clinician", 128));
        assertEquals(facility, saved.getFacilityId());
        verify(repo).save(saved);
    }
}
