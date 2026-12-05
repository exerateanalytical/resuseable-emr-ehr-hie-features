package com.opeshealth.healthcore.mpi.fhir;
import org.hl7.fhir.r4.model.HumanName;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class FhirNameTextTest {
    @Test void explicitlyFormattedTextWins() {
        var name = new HumanName().setText("Synthetic display").setFamily("Family").addGiven("Given");
        assertEquals("Synthetic display", FhirNameText.display(name));
    }
    @Test void structuredNameAndMultiplePrefixesArePreserved() {
        var name = new HumanName().addPrefix("Dr").addPrefix("Prof").addGiven("Given").addGiven("Middle").setFamily("Family").addSuffix("Jr");
        assertEquals("Dr Prof", FhirNameText.prefixes(name));
        assertEquals("Dr Prof Given Middle Family Jr", FhirNameText.display(name));
    }
    @Test void missingElementsDoNotBecomeLiteralNull() {
        assertEquals("", FhirNameText.display(new HumanName()));
        assertEquals("", FhirNameText.prefixes(new HumanName()));
        assertEquals("Family", FhirNameText.display(new HumanName().setFamily("Family")));
    }
}
