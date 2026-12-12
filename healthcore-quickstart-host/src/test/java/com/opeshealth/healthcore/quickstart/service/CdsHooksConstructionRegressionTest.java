package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.quickstart.domain.ObservationRepository;
import com.opeshealth.healthcore.service.PatientService;
import com.opeshealth.healthcore.terminology.cdss.CdsHooksEngine;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CdsHooksConstructionRegressionTest {
    @Test
    void noArgConstructorPreservesDiscoveryAndStartsWithNoHistory() {
        var service = new CdsHooksService();
        assertEquals(4, service.discoverServices().services().size());
        assertEquals(new CdsHooksService((PatientService) null, null, null).discoverServices(),
                service.discoverServices());
        assertTrue(service.getRecentEvaluations(10).isEmpty());
        assertTrue(service.getRecordedFeedback().isEmpty());
    }

    @Test
    void providerConstructorResolvesOptionalDependenciesWithoutEvaluatingPatients() {
        @SuppressWarnings("unchecked")
        ObjectProvider<PatientService> patients = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<ObservationRepository> observations = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<CdsHooksEngine> engine = mock(ObjectProvider.class);
        PatientService patientService = mock(PatientService.class);
        ObservationRepository observationRepository = mock(ObservationRepository.class);
        CdsHooksEngine cdsEngine = mock(CdsHooksEngine.class);
        when(patients.getIfAvailable()).thenReturn(patientService);
        when(observations.getIfAvailable()).thenReturn(observationRepository);
        when(engine.getIfAvailable()).thenReturn(cdsEngine);

        var service = new CdsHooksService(patients, observations, engine);
        assertEquals(new CdsHooksService(patientService, observationRepository, cdsEngine).discoverServices(),
                service.discoverServices());
        assertTrue(service.getRecentEvaluations(10).isEmpty());
        assertTrue(service.getRecordedFeedback().isEmpty());
        verify(patients).getIfAvailable();
        verify(observations).getIfAvailable();
        verify(engine).getIfAvailable();
        verifyNoInteractions(patientService, observationRepository, cdsEngine);
    }
}
