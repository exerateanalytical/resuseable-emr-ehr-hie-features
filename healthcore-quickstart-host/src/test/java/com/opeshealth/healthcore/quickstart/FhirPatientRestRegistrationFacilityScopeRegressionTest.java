package com.opeshealth.healthcore.quickstart;

import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.fhir.FhirPatientController;
import com.opeshealth.healthcore.mpi.service.MpiCommandService;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.RegisterPatientCommand;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FhirPatientRestRegistrationFacilityScopeRegressionTest {
    private static final UUID LOCAL = new UUID(0, 601);
    private static final UUID FOREIGN = new UUID(0, 602);
    private final MpiCommandService service = mock(MpiCommandService.class);
    private final MpiCommandService.PatientRepository patients = mock(MpiCommandService.PatientRepository.class);
    private final FhirPatientController controller = new FhirPatientController(service, patients);

    @BeforeEach void reset() { FacilityContext.clear(); }
    @AfterEach void clear() { FacilityContext.clear(); }

    @Test void missingContextCannotRegister() {
        deny(command(LOCAL));
    }

    @Test void foreignFacilityCannotRegister() {
        FacilityContext.setFacilityId(LOCAL);
        deny(command(FOREIGN));
    }

    @Test void missingRequestedFacilityCannotRegister() {
        FacilityContext.setFacilityId(LOCAL);
        deny(command(null));
    }

    @Test void authorizedRegistrationPreservesCommand() {
        FacilityContext.setFacilityId(LOCAL);
        var cmd = command(LOCAL);
        var saved = new PatientAggregateEntity();
        saved.setFacilityId(LOCAL);
        when(service.registerPatient(cmd)).thenReturn(saved);
        assertSame(saved, controller.register(cmd));
        verify(service).registerPatient(same(cmd));
        verifyNoMoreInteractions(service);
        verifyNoInteractions(patients);
    }

    private void deny(RegisterPatientCommand cmd) {
        var error = assertThrows(ResponseStatusException.class, () -> controller.register(cmd));
        assertEquals(403, error.getStatusCode().value());
        verifyNoInteractions(service, patients);
    }

    private static RegisterPatientCommand command(UUID facility) {
        return new RegisterPatientCommand(facility, "SYNTHETIC-601", "Synthetic", "Example",
                LocalDate.of(1990, 1, 1), "FEMALE", null, null, "en",
                null, null, null, null, null);
    }
}
