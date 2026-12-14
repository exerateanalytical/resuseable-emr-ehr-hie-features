package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.quickstart.service.SmartHealthLinkService;
import com.opeshealth.healthcore.quickstart.service.SmartHealthLinkService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SmartHealthLinkScopeRegressionTest {
    private static final String BASE = "https://synthetic.invalid";
    private static final ShlFileInput FILE = new ShlFileInput("text/plain", "fixture.txt", "synthetic only");

    private static CreateSmartHealthLinkRequest request(UUID facility, UUID patient, int cap) {
        return new CreateSmartHealthLinkRequest(facility, patient, "Synthetic", "fixture-pass", false, 1, cap, List.of(FILE));
    }

    private static ShlManifestRequest manifest() {
        return new ShlManifestRequest("synthetic-recipient", "fixture-pass", 0);
    }

    @Test
    void managementAndDisclosureRequireActiveMatchingFacility() {
        var previous = FacilityContext.getFacilityId();
        var service = new SmartHealthLinkService();
        UUID owner = UUID.randomUUID(), foreign = UUID.randomUUID(), patient = UUID.randomUUID();
        try {
            FacilityContext.clear();
            assertThrows(AccessDeniedException.class, () -> service.createSmartHealthLink(request(owner, patient, 2), BASE));
            FacilityContext.setFacilityId(owner);
            assertThrows(AccessDeniedException.class, () -> service.createSmartHealthLink(request(foreign, patient, 2), BASE));
            var link = service.createSmartHealthLink(request(null, patient, 2), BASE);
            assertEquals(owner, link.facilityId());
            var file = service.resolveManifest(link.shlId(), manifest(), BASE).files().getFirst();
            FacilityContext.setFacilityId(foreign);
            assertTrue(service.listPatientSmartHealthLinks(patient, BASE).isEmpty());
            assertThrows(NoSuchElementException.class, () -> service.resolveManifest(link.shlId(), manifest(), BASE));
            assertThrows(NoSuchElementException.class, () -> service.getEncryptedFile(link.shlId(), file.fileId()));
            assertThrows(NoSuchElementException.class, () -> service.decryptFileWithKey(link.shlId(), file.fileId(), link.symmetricKeyBase64Url()));
            assertThrows(NoSuchElementException.class, () -> service.attachEncryptedFile(link.shlId(), FILE));
            assertThrows(NoSuchElementException.class, () -> service.revokeSmartHealthLink(link.shlId(), "synthetic", BASE));
            FacilityContext.clear();
            assertThrows(AccessDeniedException.class, () -> service.listPatientSmartHealthLinks(patient, BASE));
            assertThrows(AccessDeniedException.class, () -> service.resolveManifest(link.shlId(), manifest(), BASE));
            FacilityContext.setFacilityId(owner);
            assertEquals(1, service.listPatientSmartHealthLinks(patient, BASE).getFirst().accessCount());
            assertEquals("synthetic only", service.decryptFileWithKey(link.shlId(), file.fileId(), link.symmetricKeyBase64Url()).plainContent());
        } finally {
            previous.ifPresentOrElse(FacilityContext::setFacilityId, FacilityContext::clear);
        }
    }

    @Test
    void simultaneousManifestRequestsCannotExceedCap() throws Exception {
        var previous = FacilityContext.getFacilityId();
        var service = new SmartHealthLinkService();
        UUID facility = UUID.randomUUID(), patient = UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(8);
        try {
            FacilityContext.setFacilityId(facility);
            var link = service.createSmartHealthLink(request(facility, patient, 1), BASE);
            assertThrows(SecurityException.class, () -> service.resolveManifest(link.shlId(),
                    new ShlManifestRequest("synthetic", "wrong", 0), BASE));
            var ready = new CountDownLatch(8);
            var start = new CountDownLatch(1);
            List<Future<Boolean>> attempts = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                attempts.add(pool.submit(() -> {
                    FacilityContext.setFacilityId(facility);
                    try {
                        ready.countDown();
                        if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("start timeout");
                        try {
                            service.resolveManifest(link.shlId(), manifest(), BASE);
                            return true;
                        } catch (IllegalStateException ex) {
                            assertEquals("SMART Health Link maximum access limit reached", ex.getMessage());
                            return false;
                        }
                    } finally {
                        FacilityContext.clear();
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            int accepted = 0;
            for (var attempt : attempts) if (attempt.get(10, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted);
            assertEquals(1, service.listPatientSmartHealthLinks(patient, BASE).getFirst().accessCount());
        } finally {
            pool.shutdownNow();
            previous.ifPresentOrElse(FacilityContext::setFacilityId, FacilityContext::clear);
        }
    }
}
