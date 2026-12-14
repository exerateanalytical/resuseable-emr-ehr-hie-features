package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import java.util.NoSuchElementException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static com.opeshealth.healthcore.quickstart.service.OfflineMediaSyncService.*;

class OfflineMediaFacilityScopeRegressionTest {
    private static final UUID A = new UUID(0, 101);
    private static final UUID B = new UUID(0, 102);
    private final OfflineMediaSyncService service = new OfflineMediaSyncService();

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    private InitMediaUploadRequest request(UUID facility) {
        return new InitMediaUploadRequest(facility, new UUID(0, 103),
                "synthetic-node", "synthetic.bin", "application/octet-stream",
                "SYNTHETIC", 1, 1, null, true);
    }

    private MediaChunkUploadRequest chunk() {
        return new MediaChunkUploadRequest(0, "YQ==", null);
    }

    @Test void callerCannotEstablishOrSwitchFacility() {
        assertThrows(AccessDeniedException.class, () -> service.initiateUpload(request(A)));
        FacilityContext.setFacilityId(A);
        assertThrows(AccessDeniedException.class, () -> service.initiateUpload(request(B)));
        assertEquals(A, service.initiateUpload(request(null)).facilityId());
    }

    @Test void foreignFacilityCannotReadAppendOrCompleteExistingSession() {
        FacilityContext.setFacilityId(A);
        UUID upload = service.initiateUpload(request(A)).uploadId();
        FacilityContext.setFacilityId(B);
        assertThrows(NoSuchElementException.class, () -> service.getUploadStatus(upload));
        assertThrows(NoSuchElementException.class, () -> service.uploadChunk(upload, chunk()));
        assertThrows(NoSuchElementException.class, () -> service.completeUpload(upload));
        FacilityContext.setFacilityId(A);
        assertEquals(0, service.getUploadStatus(upload).receivedChunksCount());
        assertEquals(1, service.uploadChunk(upload, chunk()).receivedChunksCount());
        assertEquals(1, service.getUploadStatus(upload).receivedChunksCount());
    }

    @Test void missingContextCannotReadAppendOrCompleteExistingSession() {
        FacilityContext.setFacilityId(A);
        UUID upload = service.initiateUpload(request(A)).uploadId();
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.getUploadStatus(upload));
        assertThrows(AccessDeniedException.class, () -> service.uploadChunk(upload, chunk()));
        assertThrows(AccessDeniedException.class, () -> service.completeUpload(upload));
        FacilityContext.setFacilityId(A);
        assertEquals(0, service.getUploadStatus(upload).receivedChunksCount());
    }
}
