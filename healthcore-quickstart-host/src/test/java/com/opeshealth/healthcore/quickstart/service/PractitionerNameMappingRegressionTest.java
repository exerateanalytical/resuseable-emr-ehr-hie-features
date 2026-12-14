package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.quickstart.domain.PractitionerEntity;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PractitionerNameMappingRegressionTest {
    @Test
    void mapsMultipleR4PrefixesAndSuffixesInOrder() {
        var entity = new PractitionerEntity();
        var incoming = new Practitioner();
        incoming.addName().setFamily("Synthetic").addGiven("Test")
                .addPrefix("Dr").addPrefix("Prof").addSuffix("MD").addSuffix("PhD");
        ReflectionTestUtils.invokeMethod(PractitionerService.class, "applyFhirFieldsToEntity", entity, incoming);
        assertEquals("Dr Prof", entity.getNamePrefix());
        assertEquals("MD PhD", entity.getNameSuffix());
        assertEquals("Synthetic", entity.getFamilyName());
        assertEquals("Test", entity.getGivenName());
    }

    @Test
    void skipsEmptyPrimitiveValuesWithoutIntroducingLiteralNull() {
        var entity = new PractitionerEntity();
        var incoming = new Practitioner();
        var name = incoming.addName().setFamily("Synthetic").addGiven("Test");
        name.getPrefix().add(new StringType());
        name.addPrefix("Dr");
        name.getSuffix().add(new StringType());
        name.addSuffix("MD");
        ReflectionTestUtils.invokeMethod(PractitionerService.class, "applyFhirFieldsToEntity", entity, incoming);
        assertEquals("Dr", entity.getNamePrefix());
        assertEquals("MD", entity.getNameSuffix());
    }

    @Test
    void omittedAffixesPreserveExistingUpdateBehavior() {
        var entity = new PractitionerEntity();
        entity.setNamePrefix("Dr");
        entity.setNameSuffix("MD");
        var incoming = new Practitioner();
        incoming.addName().setFamily("Synthetic").addGiven("Test");
        ReflectionTestUtils.invokeMethod(PractitionerService.class, "applyFhirFieldsToEntity", entity, incoming);
        assertEquals("Dr", entity.getNamePrefix());
        assertEquals("MD", entity.getNameSuffix());
    }
}
