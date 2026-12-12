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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.List;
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

    @BeforeEach void reset() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("synthetic", null,
                        List.of(new SimpleGrantedAuthority("PERM_patient:write"))));
    }
    @AfterEach void clear() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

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

    @Test void invalidSourceStateCannotCreateAnotherMerge() {
        FacilityContext.setFacilityId(LOCAL);
        var source = patient(SOURCE, LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));

        source.setActive(false);
        assertThrows(IllegalStateException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        source.setActive(true);
        source.setGoldenRecord(false);
        assertThrows(IllegalStateException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        source.setGoldenRecord(true);
        source.setSurvivingPatientId(SURVIVOR);
        assertThrows(IllegalStateException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        assertTrue(source.isActive());
        assertTrue(source.isGoldenRecord());
        assertEquals(SURVIVOR, source.getSurvivingPatientId());
        assertUnchanged(survivor);
        verify(patients, times(3)).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients, times(3)).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verifyNoMoreInteractions(patients);
        verifyNoInteractions(histories, outbox, publisher);
    }

    @Test void invalidSurvivorStateCannotMutateLocalSource() {
        FacilityContext.setFacilityId(LOCAL);
        var source = patient(SOURCE, LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));

        survivor.setActive(false);
        assertThrows(IllegalStateException.class,
                () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        survivor.setActive(true);
        survivor.setGoldenRecord(false);
        assertThrows(IllegalStateException.class,
                () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        survivor.setGoldenRecord(true);
        survivor.setSurvivingPatientId(SOURCE);
        assertThrows(IllegalStateException.class,
                () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        assertUnchanged(source);
        assertTrue(survivor.isActive());
        assertTrue(survivor.isGoldenRecord());
        assertEquals(SOURCE, survivor.getSurvivingPatientId());
        verify(patients, times(3)).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients, times(3)).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verifyNoMoreInteractions(patients);
        verifyNoInteractions(histories, outbox, publisher);
    }

    @Test void incomingLocalAliasPreventsCreatingAnotherSurvivingHop() {
        FacilityContext.setFacilityId(LOCAL);
        var source = patient(SOURCE, LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));
        when(patients.existsByFacilityIdAndSurvivingPatientId(LOCAL, SOURCE)).thenReturn(true);

        assertThrows(IllegalStateException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        assertThrows(IllegalStateException.class,
                () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
        assertUnchanged(source);
        assertUnchanged(survivor);
        verify(patients, times(2)).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients, times(2)).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verify(patients, times(2)).existsByFacilityIdAndSurvivingPatientId(LOCAL, SOURCE);
        verifyNoMoreInteractions(patients);
        verifyNoInteractions(histories, outbox, publisher);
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
        assertEquals("synthetic", history.getMergedBy());
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verify(patients).existsByFacilityIdAndSurvivingPatientId(LOCAL, SOURCE);
        verify(patients).save(source);
        verifyNoMoreInteractions(patients);
        verify(histories).save(history);
        verify(outbox).save(any(TransactionalOutboxEntity.class));
        verify(publisher).publishEvent(new MpiCommandService.PatientMergedApplicationEvent(LOCAL, SOURCE, SURVIVOR, history.getId()));
    }

    @Test void unmergeMissingContextAndDirectConflictingScopeDenied() {
        UUID historyId = new UUID(0, 706);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.unmerge(historyId, "synthetic", "correction")).getStatusCode().value());
        assertThrows(SecurityException.class,
                () -> service.unmergePatientsInFacility(LOCAL, historyId, "synthetic", "correction"));
        FacilityContext.setFacilityId(LOCAL);
        assertThrows(SecurityException.class,
                () -> service.unmergePatientsInFacility(FOREIGN, historyId, "synthetic", "correction"));
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void unmergeRejectsForeignMissingAndWrongIdentityHistory() {
        FacilityContext.setFacilityId(LOCAL);
        var foreign = mergeHistory(FOREIGN);
        var wrong = mergeHistory(LOCAL);
        UUID requested = foreign.getId();
        when(histories.findByIdAndFacilityId(requested, LOCAL))
                .thenReturn(Optional.of(foreign), Optional.of(wrong), Optional.empty());
        for (int i = 0; i < 3; i++) {
            assertThrows(NoSuchElementException.class,
                    () -> controller.unmerge(requested, "synthetic", "correction"));
        }
        assertFalse(foreign.isReversed());
        assertFalse(wrong.isReversed());
        verify(histories, times(3)).findByIdAndFacilityId(requested, LOCAL);
        verifyNoMoreInteractions(histories);
        verifyNoInteractions(patients, outbox, publisher);
    }

    @Test void unmergeRejectsForeignSourceBeforeMutation() {
        FacilityContext.setFacilityId(LOCAL);
        var history = mergeHistory(LOCAL);
        var source = mergedSource(FOREIGN);
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        assertThrows(NoSuchElementException.class,
                () -> controller.unmerge(history.getId(), "synthetic", "correction"));
        assertStillMerged(source, history);
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verifyNoMoreInteractions(patients);
        verify(histories).findByIdAndFacilityId(history.getId(), LOCAL);
        verifyNoMoreInteractions(histories);
        verifyNoInteractions(outbox, publisher);
    }

    @Test void unmergeRejectsForeignOrMissingSurvivorBeforeMutation() {
        FacilityContext.setFacilityId(LOCAL);
        var history = mergeHistory(LOCAL);
        var source = mergedSource(LOCAL);
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL))
                .thenReturn(Optional.of(patient(SURVIVOR, FOREIGN)), Optional.empty());
        for (int i = 0; i < 2; i++) {
            assertThrows(NoSuchElementException.class,
                    () -> controller.unmerge(history.getId(), "synthetic", "correction"));
            assertStillMerged(source, history);
        }
        verify(patients, times(2)).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients, times(2)).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verifyNoMoreInteractions(patients);
        verify(histories, times(2)).findByIdAndFacilityId(history.getId(), LOCAL);
        verifyNoMoreInteractions(histories);
        verifyNoInteractions(outbox, publisher);
    }

    @Test void unmergeRejectsStaleHistoryAndAlreadyReversedHistory() {
        FacilityContext.setFacilityId(LOCAL);
        var history = mergeHistory(LOCAL);
        var source = mergedSource(LOCAL);
        UUID newPointer = new UUID(0, 707);
        source.setSurvivingPatientId(newPointer);
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(patient(SURVIVOR, LOCAL)));
        assertThrows(IllegalStateException.class,
                () -> controller.unmerge(history.getId(), "synthetic", "correction"));
        assertEquals(newPointer, source.getSurvivingPatientId());
        assertFalse(source.isActive());
        assertFalse(history.isReversed());
        history.setReversed(true);
        assertThrows(IllegalStateException.class,
                () -> controller.unmerge(history.getId(), "synthetic", "correction"));
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verifyNoMoreInteractions(patients);
        verify(histories, times(2)).findByIdAndFacilityId(history.getId(), LOCAL);
        verifyNoMoreInteractions(histories);
        verifyNoInteractions(outbox, publisher);
    }

    @Test void unmergeRejectsAlreadyActiveSourceBeforeMutation() {
        FacilityContext.setFacilityId(LOCAL);
        var history = mergeHistory(LOCAL);
        var source = mergedSource(LOCAL);
        source.setActive(true);
        var survivor = patient(SURVIVOR, LOCAL);
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));

        assertThrows(IllegalStateException.class,
                () -> controller.unmerge(history.getId(), "synthetic", "correction"));
        assertTrue(source.isActive());
        assertFalse(source.isGoldenRecord());
        assertEquals(SURVIVOR, source.getSurvivingPatientId());
        assertFalse(history.isReversed());
        assertUnchanged(survivor);
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verifyNoMoreInteractions(patients);
        verify(histories).findByIdAndFacilityId(history.getId(), LOCAL);
        verifyNoMoreInteractions(histories);
        verifyNoInteractions(outbox, publisher);
    }

    @Test void unmergeRejectsInvalidSurvivorStateBeforeMutation() {
        FacilityContext.setFacilityId(LOCAL);
        var history = mergeHistory(LOCAL);
        var source = mergedSource(LOCAL);
        var inactive = patient(SURVIVOR, LOCAL);
        inactive.setActive(false);
        var nonGolden = patient(SURVIVOR, LOCAL);
        nonGolden.setGoldenRecord(false);
        var linked = patient(SURVIVOR, LOCAL);
        UUID nextSurvivor = new UUID(0, 708);
        linked.setSurvivingPatientId(nextSurvivor);
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL))
                .thenReturn(Optional.of(inactive), Optional.of(nonGolden), Optional.of(linked));

        for (int i = 0; i < 3; i++) {
            assertThrows(IllegalStateException.class,
                    () -> service.unmergePatientsInFacility(LOCAL, history.getId(), "synthetic", "correction"));
            assertStillMerged(source, history);
        }
        assertFalse(inactive.isActive());
        assertFalse(nonGolden.isGoldenRecord());
        assertEquals(nextSurvivor, linked.getSurvivingPatientId());
        verify(patients, times(3)).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients, times(3)).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verifyNoMoreInteractions(patients);
        verify(histories, times(3)).findByIdAndFacilityId(history.getId(), LOCAL);
        verifyNoMoreInteractions(histories);
        verifyNoInteractions(outbox, publisher);
    }

    @Test void authorizedUnmergeRestoresSourceAndEmitsEvent() {
        FacilityContext.setFacilityId(LOCAL);
        var history = mergeHistory(LOCAL);
        var source = mergedSource(LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));
        when(histories.save(history)).thenReturn(history);
        assertSame(history, controller.unmerge(history.getId(), "synthetic", "correction"));
        assertUnchanged(source);
        assertUnchanged(survivor);
        assertTrue(history.isReversed());
        assertEquals("REVERSED by synthetic: correction", history.getReason());
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verify(patients).save(source);
        verifyNoMoreInteractions(patients);
        verify(histories).findByIdAndFacilityId(history.getId(), LOCAL);
        verify(histories).save(history);
        verifyNoMoreInteractions(histories);
        verify(outbox).save(any(TransactionalOutboxEntity.class));
        verify(publisher).publishEvent(new MpiCommandService.PatientUnmergedApplicationEvent(
                LOCAL, SOURCE, SURVIVOR, history.getId()));
    }

    @Test void spoofedActorRejectedByControllerAndDirectServiceBeforeLookup() {
        FacilityContext.setFacilityId(LOCAL);
        UUID historyId = new UUID(0, 706);
        assertThrows(AccessDeniedException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "forged", "duplicate"));
        assertThrows(AccessDeniedException.class,
                () -> controller.unmerge(historyId, "forged", "correction"));
        assertThrows(AccessDeniedException.class,
                () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "forged", "duplicate"));
        assertThrows(AccessDeniedException.class,
                () -> service.unmergePatientsInFacility(LOCAL, historyId, "forged", "correction"));
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void missingAnonymousUnauthenticatedAndBlankActorsDeniedBeforeLookup() {
        FacilityContext.setFacilityId(LOCAL);
        UUID historyId = new UUID(0, 706);
        SecurityContextHolder.clearContext();
        assertActorsDenied(historyId, "synthetic");
        SecurityContextHolder.getContext().setAuthentication(
                new AnonymousAuthenticationToken("test-key", "synthetic",
                        List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        assertActorsDenied(historyId, "synthetic");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("synthetic", null));
        assertActorsDenied(historyId, "synthetic");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(" ", null,
                        List.of(new SimpleGrantedAuthority("PERM_patient:write"))));
        assertActorsDenied(historyId, " ");
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void readOnlyAndUnprivilegedActorsCannotMergeOrReverse() {
        FacilityContext.setFacilityId(LOCAL);
        UUID historyId = new UUID(0, 706);
        for (var authorities : List.of(
                List.of(new SimpleGrantedAuthority("PERM_patient:read")),
                List.<SimpleGrantedAuthority>of())) {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken("synthetic", null, authorities));
            assertThrows(AccessDeniedException.class,
                    () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate"));
            assertThrows(AccessDeniedException.class,
                    () -> service.unmergePatientsInFacility(LOCAL, historyId, "synthetic", "correction"));
            assertActorsDenied(historyId, "synthetic");
        }
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void facilityManagerRetainsAuthorizedMergeAndReversal() {
        FacilityContext.setFacilityId(LOCAL);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("synthetic", null,
                        List.of(new SimpleGrantedAuthority("PERM_facility:manage"))));
        var source = patient(SOURCE, LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));
        when(histories.save(any(PatientMergeHistoryEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var history = service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, "synthetic", "duplicate");
        assertStillMerged(source, history);
        assertEquals("synthetic", history.getMergedBy());
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));

        assertSame(history, service.unmergePatientsInFacility(LOCAL, history.getId(), "synthetic", "correction"));
        assertUnchanged(source);
        assertUnchanged(survivor);
        assertTrue(history.isReversed());
        verify(patients, times(2)).save(source);
        verify(histories, times(2)).save(history);
        verify(outbox, times(2)).save(any(TransactionalOutboxEntity.class));
        verify(publisher).publishEvent(new MpiCommandService.PatientMergedApplicationEvent(
                LOCAL, SOURCE, SURVIVOR, history.getId()));
        verify(publisher).publishEvent(new MpiCommandService.PatientUnmergedApplicationEvent(
                LOCAL, SOURCE, SURVIVOR, history.getId()));
    }

    @Test void oversizedMergeAuditFieldsRejectedBeforeLookup() {
        FacilityContext.setFacilityId(LOCAL);
        assertThrows(IllegalArgumentException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, "synthetic", "r".repeat(301)));
        String longActor = "a".repeat(121);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(longActor, null,
                        List.of(new SimpleGrantedAuthority("PERM_patient:write"))));
        assertThrows(IllegalArgumentException.class,
                () -> service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, longActor, "duplicate"));
        verifyNoInteractions(patients, histories, outbox, publisher);
    }

    @Test void mergeAuditFieldsAtCapacityPreserveEvidence() {
        FacilityContext.setFacilityId(LOCAL);
        String actor = "a".repeat(120);
        String reason = "r".repeat(300);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null,
                        List.of(new SimpleGrantedAuthority("PERM_patient:write"))));
        var source = patient(SOURCE, LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));
        when(histories.save(any(PatientMergeHistoryEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var history = service.mergePatientsInFacility(LOCAL, SOURCE, SURVIVOR, actor, reason);
        assertEquals(actor, history.getMergedBy());
        assertEquals(reason, history.getReason());
        assertStillMerged(source, history);
    }

    @Test void reversalAuditCapacityCheckedBeforeMutationAndExactBoundaryPreserved() {
        FacilityContext.setFacilityId(LOCAL);
        var history = mergeHistory(LOCAL);
        var source = mergedSource(LOCAL);
        var survivor = patient(SURVIVOR, LOCAL);
        String suffix = " | REVERSED by synthetic: correction";
        String original = "r".repeat(300 - suffix.length());
        history.setReason(original);
        when(histories.findByIdAndFacilityId(history.getId(), LOCAL)).thenReturn(Optional.of(history));
        when(patients.findByIdAndFacilityId(SOURCE, LOCAL)).thenReturn(Optional.of(source));
        when(patients.findByIdAndFacilityId(SURVIVOR, LOCAL)).thenReturn(Optional.of(survivor));

        assertThrows(IllegalArgumentException.class,
                () -> service.unmergePatientsInFacility(LOCAL, history.getId(), "synthetic", "correction!"));
        assertStillMerged(source, history);
        assertEquals(original, history.getReason());
        assertUnchanged(survivor);
        verify(patients).findByIdAndFacilityId(SOURCE, LOCAL);
        verify(patients).findByIdAndFacilityId(SURVIVOR, LOCAL);
        verify(histories).findByIdAndFacilityId(history.getId(), LOCAL);
        verifyNoMoreInteractions(patients, histories);
        verifyNoInteractions(outbox, publisher);

        when(histories.save(any(PatientMergeHistoryEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        assertSame(history, service.unmergePatientsInFacility(LOCAL, history.getId(), "synthetic", "correction"));
        assertEquals(original + suffix, history.getReason());
        assertEquals(300, history.getReason().length());
        assertTrue(history.isReversed());
        assertUnchanged(source);
        verify(patients).save(source);
        verify(histories).save(history);
        verify(outbox).save(any(TransactionalOutboxEntity.class));
    }

    private void assertActorsDenied(UUID historyId, String actor) {
        assertThrows(AccessDeniedException.class,
                () -> controller.merge(LOCAL, SOURCE, SURVIVOR, actor, "duplicate"));
        assertThrows(AccessDeniedException.class,
                () -> controller.unmerge(historyId, actor, "correction"));
    }

    private static PatientMergeHistoryEntity mergeHistory(UUID facility) {
        var history = new PatientMergeHistoryEntity();
        history.setFacilityId(facility);
        history.setSourcePatientId(SOURCE);
        history.setSurvivingPatientId(SURVIVOR);
        history.setMergedBy("synthetic");
        return history;
    }

    private static PatientAggregateEntity mergedSource(UUID facility) {
        var source = patient(SOURCE, facility);
        source.setGoldenRecord(false);
        source.setActive(false);
        source.setSurvivingPatientId(SURVIVOR);
        return source;
    }

    private static void assertStillMerged(PatientAggregateEntity source, PatientMergeHistoryEntity history) {
        assertFalse(source.isGoldenRecord());
        assertFalse(source.isActive());
        assertEquals(SURVIVOR, source.getSurvivingPatientId());
        assertFalse(history.isReversed());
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
