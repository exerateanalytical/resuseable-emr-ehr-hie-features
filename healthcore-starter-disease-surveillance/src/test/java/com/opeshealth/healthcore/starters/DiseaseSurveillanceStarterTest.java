package com.opeshealth.healthcore.starters;

import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.ContactTracingLinkEntity;
import com.opeshealth.healthcore.publichealth.domain.PublicHealthEntities.SurveillanceCaseEntity;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.ContactTracingRepository;
import com.opeshealth.healthcore.publichealth.service.PublicHealthService.SurveillanceCaseRepository;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import com.opeshealth.healthcore.starters.DiseaseSurveillanceStarter.*;
import org.junit.jupiter.api.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiseaseSurveillanceStarterTest {
    private final UUID facility = UUID.randomUUID();
    private final String district = "SYNTHETIC-DISTRICT";
    private final SurveillanceCaseRepository cases = mock(SurveillanceCaseRepository.class);
    private final ContactTracingRepository contacts = mock(ContactTracingRepository.class);
    private final SurveillanceReadAuthority authority = mock(SurveillanceReadAuthority.class);
    private final PublicHealthService publicHealth = mock(PublicHealthService.class);
    private final IdsrEpidemicIntelligenceService service =
            new IdsrEpidemicIntelligenceService(publicHealth, cases, contacts, authority);
    private final SurveillanceCaseEntity index = row();

    private SurveillanceCaseEntity row() {
        var c = new SurveillanceCaseEntity();
        c.setFacilityId(facility);
        c.setPatientId(UUID.randomUUID());
        c.setDistrictCode(district);
        c.setDiseaseIcd10("A00.9");
        c.setCaseClassification("CONFIRMED");
        return c;
    }

    private ContactTracingLinkEntity link(UUID indexId) {
        var l = new ContactTracingLinkEntity();
        l.setIndexCaseId(indexId);
        l.setExposureType("HOUSEHOLD");
        l.setFollowUpStatus("SYMPTOMATIC_CONVERTED");
        return l;
    }

    @BeforeEach
    void setup() {
        FacilityContext.setFacilityId(facility);
        var actor = new UsernamePasswordAuthenticationToken("synthetic-reader", "unused",
                List.of(new SimpleGrantedAuthority("PERM_surveillance:report")));
        SecurityContextHolder.getContext().setAuthentication(actor);
        when(authority.mayReadDistrictSnapshot(actor, facility, district)).thenReturn(true);
        when(authority.mayReadContactRing(actor, facility, index.getId())).thenReturn(true);
    }

    @AfterEach
    void cleanup() {
        FacilityContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void returnsScopedRecordedCasesAndLinksWithoutInventingLabRiskOrAttackRate() {
        var contact = link(index.getId());
        when(cases.findByFacilityIdAndDistrictCode(facility, district)).thenReturn(List.of(index));
        when(cases.findByIdAndFacilityId(index.getId(), facility)).thenReturn(Optional.of(index));
        when(contacts.findByIndexCaseId(index.getId())).thenReturn(List.of(contact));
        var bulletin = service.generateDistrictBulletin(district);
        assertEquals(1, bulletin.totalNotifiableCases());
        assertEquals(1, bulletin.recordedConfirmedClassifications());
        assertEquals(Map.of("A00.9", 1), bulletin.casesByIcd10());
        assertNull(bulletin.labConfirmedCases());
        assertNull(bulletin.activeOutbreakAlerts());
        var ring = service.analyzeContactTracingRing(index.getId());
        assertEquals(1, ring.totalContactsTraced());
        assertEquals(1, ring.recordedSymptomaticConversionStatuses());
        assertEquals(List.of(contact.getId()), ring.contactLinkIds());
        assertNull(ring.highRiskContacts());
        assertNull(ring.symptomaticContactsConverted());
        assertNull(ring.secondaryAttackRatePercent());
        verify(cases, never()).findByDistrictCode(anyString());
        verify(contacts, never()).findAll();
    }

    @Test
    void rejectsMissingAuthorityAuthenticationFacilityAndUnauthorizedScopeBeforeQuery() {
        var unconfigured = new IdsrEpidemicIntelligenceService(publicHealth, cases, contacts);
        assertThrows(AccessDeniedException.class, () -> unconfigured.generateDistrictBulletin(district));
        assertThrows(AccessDeniedException.class, () -> service.generateDistrictBulletin("OTHER"));
        assertThrows(AccessDeniedException.class, () -> service.analyzeContactTracingRing(UUID.randomUUID()));
        SecurityContextHolder.clearContext();
        assertThrows(AccessDeniedException.class, () -> service.analyzeContactTracingRing(index.getId()));
        FacilityContext.clear();
        assertThrows(AccessDeniedException.class, () -> service.generateDistrictBulletin(district));
        verifyNoInteractions(cases, contacts);
    }

    @Test
    void rejectsForeignDistrictAndDuplicateRows() {
        var foreign = row();
        foreign.setFacilityId(UUID.randomUUID());
        when(cases.findByFacilityIdAndDistrictCode(facility, district)).thenReturn(List.of(foreign));
        assertThrows(AccessDeniedException.class, () -> service.generateDistrictBulletin(district));
        var other = row();
        other.setDistrictCode("OTHER");
        when(cases.findByFacilityIdAndDistrictCode(facility, district)).thenReturn(List.of(other));
        assertThrows(AccessDeniedException.class, () -> service.generateDistrictBulletin(district));
        when(cases.findByFacilityIdAndDistrictCode(facility, district)).thenReturn(List.of(index, index));
        assertThrows(IllegalStateException.class, () -> service.generateDistrictBulletin(district));
    }

    @Test
    void requiresScopedIndexBeforeContactLookup() {
        when(cases.findByIdAndFacilityId(index.getId(), facility)).thenReturn(Optional.empty());
        assertThrows(AccessDeniedException.class, () -> service.analyzeContactTracingRing(index.getId()));
        index.setFacilityId(UUID.randomUUID());
        when(cases.findByIdAndFacilityId(index.getId(), facility)).thenReturn(Optional.of(index));
        assertThrows(AccessDeniedException.class, () -> service.analyzeContactTracingRing(index.getId()));
        verifyNoInteractions(contacts);
    }

    @Test
    void rejectsUnexpectedAndDuplicateLinksAndDoesNotReportZeroAttackRateForEmptyRing() {
        when(cases.findByIdAndFacilityId(index.getId(), facility)).thenReturn(Optional.of(index));
        when(contacts.findByIndexCaseId(index.getId())).thenReturn(List.of(link(UUID.randomUUID())));
        assertThrows(AccessDeniedException.class, () -> service.analyzeContactTracingRing(index.getId()));
        var l = link(index.getId());
        when(contacts.findByIndexCaseId(index.getId())).thenReturn(List.of(l, l));
        assertThrows(IllegalStateException.class, () -> service.analyzeContactTracingRing(index.getId()));
        when(contacts.findByIndexCaseId(index.getId())).thenReturn(List.of());
        var empty = service.analyzeContactTracingRing(index.getId());
        assertEquals(0, empty.totalContactsTraced());
        assertNull(empty.secondaryAttackRatePercent());
    }
}
