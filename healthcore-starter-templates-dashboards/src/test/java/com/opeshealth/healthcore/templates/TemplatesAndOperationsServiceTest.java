package com.opeshealth.healthcore.templates;

import com.opeshealth.healthcore.templates.domain.TemplatesAndOnboardingEntities.*;
import com.opeshealth.healthcore.templates.service.TemplatesAndOperationsService;
import com.opeshealth.healthcore.templates.service.TemplatesAndOperationsService.*;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TemplatesAndOperationsServiceTest {

    private FacilityNodeRepository facilityRepo;
    private DocumentTemplateRepository templateRepo;
    private QuestionnaireResponseRepository responseRepo;
    private BackupManifestRepository backupRepo;
    private EdgeDrStateRepository edgeDrRepo;
    private TemplatesAndOperationsService service;

    @BeforeEach
    void setUp() {
        facilityRepo = mock(FacilityNodeRepository.class);
        templateRepo = mock(DocumentTemplateRepository.class);
        responseRepo = mock(QuestionnaireResponseRepository.class);
        backupRepo = mock(BackupManifestRepository.class);
        edgeDrRepo = mock(EdgeDrStateRepository.class);
        when(facilityRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(responseRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(backupRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        when(edgeDrRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new TemplatesAndOperationsService(
                facilityRepo, templateRepo, responseRepo, backupRepo, edgeDrRepo,
                mock(JdbcTemplate.class), List.of());
    }

    @Test
    void patientExportBindsFacilityBeforeStreamingAndEscapesCsv() throws Exception {
        UUID facilityId = UUID.randomUUID();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet row = mock(ResultSet.class);
        when(row.getString("family_name")).thenReturn("Synthetic, \"Patient\"");
        when(row.getString("given_name")).thenReturn("=formula");
        doAnswer(call -> {
            call.getArgument(1, RowCallbackHandler.class).processRow(row);
            return null;
        }).when(jdbc).query(contains("WHERE facility_id = ?"), any(RowCallbackHandler.class), eq(facilityId));
        var controller = new TemplatesAndOpsController(service, templateRepo, responseRepo, jdbc);

        assertThrows(IllegalStateException.class, controller::exportPatientsCsv);
        FacilityContext.setFacilityId(facilityId);
        org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody stream;
        try {
            stream = controller.exportPatientsCsv().getBody();
        } finally {
            FacilityContext.clear();
        }
        var bytes = new ByteArrayOutputStream();
        assertNotNull(stream);
        stream.writeTo(bytes);
        assertTrue(bytes.toString(StandardCharsets.UTF_8).contains("\"Synthetic, \"\"Patient\"\"\",\"'=formula\""));
        verify(jdbc).query(contains("WHERE facility_id = ?"), any(RowCallbackHandler.class), eq(facilityId));
    }

    @Test
    void buildsRoleDashboardAndVerifiesBackupRestoreAndFailoverState() {
        Map<String, Object> dash = service.buildRoleDashboard("CLINICIAN");
        assertNotNull(dash);
        assertFalse(dash.isEmpty());

        assertThrows(UnsupportedOperationException.class, () ->
                service.recordBackupSnapshot("postgresql", "s3://backups/healthcore-2026.dump"));
        verify(backupRepo, never()).save(any());

        UUID facId = UUID.randomUUID();
        EdgeDrStateEntity state = service.setFailoverMode(facId, "EDGE_ISOLATED", "WAN fiber cut", "ops.lead");
        assertEquals("EDGE_ISOLATED", state.getFailoverMode());
    }
    @Test
    void recordsRestoreOnlyAfterExternalVerifierCompletes() {
        BackupProviderSpi provider = mock(BackupProviderSpi.class);
        when(provider.dbEngine()).thenReturn("POSTGRESQL");
        String uri = "s3://backups/synthetic.dump";
        BackupManifestEntity manifest = new BackupManifestEntity();
        manifest.setDbEngine("POSTGRESQL");
        manifest.setSnapshotUri(uri);
        manifest.setSha256Checksum("a".repeat(64));
        when(provider.executeSnapshot(eq(uri), any(JdbcTemplate.class))).thenReturn(manifest);
        when(backupRepo.findById(manifest.getId())).thenReturn(Optional.of(manifest));
        var withProvider = new TemplatesAndOperationsService(facilityRepo, templateRepo, responseRepo,
                backupRepo, edgeDrRepo, mock(JdbcTemplate.class), List.of(provider));

        assertFalse(withProvider.recordBackupSnapshot("postgresql", uri).isRestoreVerified());
        doThrow(new IllegalStateException("Restore could not be completed")).when(provider).verifyRestore(manifest);
        assertThrows(IllegalStateException.class, () -> withProvider.verifyRestoreDrill(manifest.getId()));
        assertFalse(manifest.isRestoreVerified());
        doNothing().when(provider).verifyRestore(manifest);
        assertTrue(withProvider.verifyRestoreDrill(manifest.getId()).isRestoreVerified());
    }

}
