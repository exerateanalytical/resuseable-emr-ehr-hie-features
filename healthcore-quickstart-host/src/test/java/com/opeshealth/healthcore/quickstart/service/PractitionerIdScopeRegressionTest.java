package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.quickstart.domain.PractitionerEntity;
import com.opeshealth.healthcore.quickstart.domain.PractitionerRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PractitionerIdScopeRegressionTest {
    private final UUID facility = UUID.randomUUID();
    private final UUID otherFacility = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final PractitionerRepository repo = mock(PractitionerRepository.class);
    private final OutboxRelayService.OutboxRepository outbox = mock(OutboxRelayService.OutboxRepository.class);
    private final PractitionerService service = new PractitionerService(repo, outbox);

    @Test
    void missingScopeDeniesReadsAndMutationsBeforeLookup() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.clear();
            assertThrows(AccessDeniedException.class, () -> service.findPractitionerById(id));
            assertThrows(AccessDeniedException.class, () -> service.getPractitionerById(id));
            assertThrows(AccessDeniedException.class, () -> service.updateFromFhirJson(id, "{}", null));
            assertThrows(AccessDeniedException.class, () -> service.deactivatePractitioner(id));
            assertThrows(AccessDeniedException.class, () -> service.deletePractitioner(id));
            verifyNoInteractions(repo, outbox);
        } finally {
            restore(previous);
        }
    }

    @Test
    void mismatchedRowsCannotBeReadOrMutated() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facility);
            PractitionerEntity foreign = row(id, otherFacility);
            PractitionerEntity wrongId = row(UUID.randomUUID(), facility);
            when(repo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.of(foreign));
            assertTrue(service.findPractitionerById(id).isEmpty());
            assertThrows(NoSuchElementException.class, () -> service.getPractitionerById(id));
            assertThrows(NoSuchElementException.class, () -> service.updateFromFhirJson(id, "{}", null));
            assertThrows(NoSuchElementException.class, () -> service.deactivatePractitioner(id));
            assertThrows(NoSuchElementException.class, () -> service.deletePractitioner(id));
            assertTrue(foreign.isActive());
            when(repo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.of(wrongId));
            assertTrue(service.findPractitionerById(id).isEmpty());
            when(repo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.empty());
            assertTrue(service.findPractitionerById(id).isEmpty());
            assertThrows(NoSuchElementException.class, () -> service.getPractitionerById(id));
            verify(repo, times(8)).findByIdAndFacilityId(id, facility);
            verifyNoMoreInteractions(repo);
            verifyNoInteractions(outbox);
        } finally {
            restore(previous);
        }
    }

    @Test
    void ownedRecordCanBeReadAndNullIdDoesNotQuery() {
        var previous = FacilityContext.getFacilityId();
        try {
            FacilityContext.setFacilityId(facility);
            PractitionerEntity owned = row(id, facility);
            when(repo.findByIdAndFacilityId(id, facility)).thenReturn(Optional.of(owned));
            assertSame(owned, service.getPractitionerById(id));
            assertEquals(Optional.of(owned), service.findPractitionerById(id));
            assertThrows(IllegalArgumentException.class, () -> service.findPractitionerById(null));
            verify(repo, times(2)).findByIdAndFacilityId(id, facility);
            verifyNoMoreInteractions(repo);
            verifyNoInteractions(outbox);
        } finally {
            restore(previous);
        }
    }

    private static PractitionerEntity row(UUID id, UUID facility) {
        PractitionerEntity entity = new PractitionerEntity();
        entity.setId(id);
        entity.setFacilityId(facility);
        entity.setFamilyName("Synthetic");
        entity.setGivenName("Practitioner");
        return entity;
    }

    private static void restore(Optional<UUID> previous) {
        if (previous.isPresent()) FacilityContext.setFacilityId(previous.get());
        else FacilityContext.clear();
    }
}
