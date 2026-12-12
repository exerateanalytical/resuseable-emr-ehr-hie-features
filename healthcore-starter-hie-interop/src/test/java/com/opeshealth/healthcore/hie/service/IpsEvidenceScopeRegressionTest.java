package com.opeshealth.healthcore.hie.service;

import com.opeshealth.healthcore.hie.domain.HieEntities.DicomStudyEntity;
import com.opeshealth.healthcore.hie.domain.HieEntities.IheDocumentEntity;
import com.opeshealth.healthcore.mpi.domain.MpiEntities.PatientAggregateEntity;
import com.opeshealth.healthcore.mpi.service.MpiCommandService.PatientRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IpsEvidenceScopeRegressionTest {
    private final UUID facility = UUID.randomUUID();
    private final PatientAggregateEntity patient = new PatientAggregateEntity();
    private final PatientRepository patients = mock(PatientRepository.class);
    private final HieInteropService.IheDocumentRepository documents = mock(HieInteropService.IheDocumentRepository.class);
    private final HieInteropService.DicomStudyRepository studies = mock(HieInteropService.DicomStudyRepository.class);
    private final HieInteropService service = new HieInteropService(patients,
            mock(HieInteropService.FhirSubscriptionRepository.class), studies,
            mock(HieInteropService.HieDlqRepository.class), documents, mock(JdbcTemplate.class));

    @BeforeEach
    void setup() {
        SecurityContextHolder.clearContext();
        FacilityContext.setFacilityId(facility);
        patient.setFacilityId(facility);
        patient.setGivenName("Synthetic");
        patient.setFamilyName("Example");
        patient.setGender("female");
        patient.setMrn("SYNTHETIC-IPS-01");
        when(patients.findByIdAndFacilityId(patient.getId(), facility)).thenReturn(Optional.of(patient));
    }

    @AfterEach
    void cleanup() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    private IheDocumentEntity document(UUID f, UUID p) {
        IheDocumentEntity d = new IheDocumentEntity();
        d.setFacilityId(f);
        d.setPatientId(p);
        d.setDocumentTypeLoinc("34133-9");
        d.setTitle("Synthetic discharge summary");
        d.setContentType("application/pdf");
        d.setContentUrlOrBase64("https://example.invalid/synthetic.pdf");
        return d;
    }

    private DicomStudyEntity study(UUID f, UUID p) {
        DicomStudyEntity s = new DicomStudyEntity();
        s.setFacilityId(f);
        s.setPatientId(p);
        s.setStudyInstanceUid("1.2.840.10008.5.1.4.1.1.2.999");
        s.setModality("CR");
        s.setStudyDescription("Synthetic imaging");
        return s;
    }

    @Test
    void scopedEvidenceRemainsPreliminary() {
        when(documents.findByFacilityIdAndPatientIdOrderByIndexedAtDesc(facility, patient.getId()))
                .thenReturn(List.of(document(facility, patient.getId())));
        when(studies.findByFacilityIdAndPatientIdOrderByStudyDateDesc(facility, patient.getId()))
                .thenReturn(List.of(study(facility, patient.getId())));
        String summary = service.generateIpsSummaryBundle(patient.getId());
        assertTrue(summary.contains("Synthetic discharge summary"));
        assertTrue(summary.contains("Synthetic imaging"));
        assertTrue(summary.contains("preliminary"));
        assertTrue(summary.contains("notasked"));
    }

    @Test
    void rejectsForeignFacilityDocumentEvenWithValidDocument() {
        when(documents.findByFacilityIdAndPatientIdOrderByIndexedAtDesc(facility, patient.getId()))
                .thenReturn(List.of(document(facility, patient.getId()), document(UUID.randomUUID(), patient.getId())));
        assertThrows(AccessDeniedException.class, () -> service.generateIpsSummaryBundle(patient.getId()));
    }

    @Test
    void rejectsForeignPatientImagingEvenWithinFacility() {
        when(studies.findByFacilityIdAndPatientIdOrderByStudyDateDesc(facility, patient.getId()))
                .thenReturn(List.of(study(facility, UUID.randomUUID())));
        assertThrows(AccessDeniedException.class, () -> service.generateIpsSummaryBundle(patient.getId()));
    }

    @Test
    void rejectsMismatchedPatientBeforeEvidenceLookup() {
        PatientAggregateEntity foreign = new PatientAggregateEntity();
        foreign.setFacilityId(facility);
        when(patients.findByIdAndFacilityId(patient.getId(), facility)).thenReturn(Optional.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.generateIpsSummaryBundle(patient.getId()));
        verifyNoInteractions(documents, studies);
    }

    @Test
    void rejectsMissingFacilityBeforeLookup() {
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.generateIpsSummaryBundle(patient.getId()));
        verifyNoInteractions(patients, documents, studies);
    }
}
