package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientMergeHistoryEntity;
import com.opeshealth.healthcore.mpi.fhir.FhirPatientController;
import com.opeshealth.healthcore.mpi.service.MpiCommandService;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientMergeRepository;
import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.web.server.ResponseStatusException;

import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FhirPatientRestMergeFacilityScopeRegressionTest {
    private static final UUID LOCAL = new UUID(0, 701);
    private static final UUID FOREIGN = new UUID(0, 702);
    private static final UUID SOURCE = new UUID(0, 703);
    private static final UUID SURVIVOR = new UUID(0, 704);
    private final PatientRepository patients = mock(PatientRepository.class);
    private final PatientMergeRepository histories = mock(PatientMergeRepository.class);
    private final OutboxRelayService.OutboxRepository outbox = mock(OutboxRelayService.OutboxRepository.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final MpiCommandService service = new MpiCommandService(patients, null, null, null, histories, outbox, publisher);
    private final FhirPatientController controller = new FhirPatientController(service, patients);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    @Test void missingAndConflictingRequestScopeDeniedBeforeLookup() {
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate")).getStatusCode().value());
        FacilityContext.setFacilityId(LOCAL);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.merge(FOREIGN, SOURCE, SURVIVOR, "synthetic", "duplicate")).getStatusCode().value());
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void directServiceRejectsMissingAndConflictingScope() {
        assertThrows(SecurityException.class,
                () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        FacilityContext.setFacilityId(LOCAL);
        assertThrows(SecurityException.class,
                () -> service.mergePatientsInFacility(FOREIGN, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void foreignSourceCannotBeMerged() {
        FacilityContext.setFacilityId(LOCAL);
        var source = patient(SOURCE, FOREIGN);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        assertThrows(NoSuchElementException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        assertUnchanged(source);
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verifyNoMoreInteractions(patients);
        verifyNoInteractions(histories, outbox, publisher);
    }

    @Test void foreignOrWrongIdentitySurvivorCannotMutateLocalSource() {
        FacilityContext.setFacilityId(LOCAL);
        var source = patient(SOURCE, LOCAL);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL))
                .thenReturn(Optional.of(patient(SURVIVOR, FOREIGN)), Optional.of(patient(new UUID(0, 705), LOCAL)), Optional.empty());
        for (int i = 0; i < 3; i++) {
            assertThrows(NoSuchElementException.class,
                    () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
            assertUnchanged(source);
        }
        verify(patients, times(3)).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients, times(3)).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verifyNoMoreInteractions(patients);
        verifyNoInteractions(histories, outbox, publisher);
    }

    @Test void identicalPatientIdsRejectedBeforeLookup() {
        FacilityContext.setFacilityId(LOCAL);
        assertThrows(IllegalArgumentException.class,
                () -> controller.merge(LOCAL, SOURCE, SOURCE, "synthetic", "duplicate"));
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void authorizedMergePersistsHistoryAndEvents() {
        FacilityContext.setFacilityId(LOCAL);
        var source = patient(SOURCE, LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));
        when(histories.save(any(PatientMergeHistoryEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var history = (PatientMergeHistoryEntity) controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate");
        assertFalse(source.isActive());
        assertFalse(source.isGoldenRecord());
        assertEquals(SURVIVOR, source.getSurvivingPatientId());
        assertUnchanged(survivor);
        assertEquals(LOCAL, history.getFacilityId());
        assertEquals(SOURCE, history.getSourcePatientId());
        assertEquals(SURVIVOR, history.getSurvivingPatientId());
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verify(patients).save(source);
        verifyNoMoreInteractions(patients);
        verify(histories).save(history);
        verify(outbox).save(any(TransactionalOutboxEntity.class));
        verify(publisher).publishEvent(new MpiCommandService.PatientMergedApplicationEvent(LOCAL, SOURCE, SURVIVOR, history.getId()));
    }

    private static PatientAggregateEntity patient(UUID id, UUID facility) {
        var p = new PatientAggregateEntity();
        p.setId(id);
        p.setFacilityId(facility);
        p.setActive(true);
        p.setGoldenRecord(true);
        return p;
    }

    private static void assertUnchanged(PatientAggregateEntity p) {
        assertTrue(p.isActive());
        assertTrue(p.isGoldenRecord());
        assertNull(p.getSurvivingPatientId());
    }
}
