package com.opeshealth.healthcore.mpi.fhir;

import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.StringType;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** FHIR R4 display helpers using supported element accessors, not R5 convenience methods. */
public final class FhirNameText {
    private FhirNameText() {}

    public static String prefixes(HumanName name) {
        return join(name.getPrefix().stream().map(StringType::getValue));
    }

    public static String display(HumanName name) {
        if (name.hasText() && name.getText() != null && !name.getText().isBlank()) {
            return name.getText();
        }
        return join(Stream.concat(
                Stream.concat(name.getPrefix().stream().map(StringType::getValue),
                              name.getGiven().stream().map(StringType::getValue)),
                Stream.concat(Stream.of(name.getFamily()),
                              name.getSuffix().stream().map(StringType::getValue))));
    }

    private static String join(Stream<String> values) {
        return values.filter(Objects::nonNull).map(String::trim)
                .filter(v -> !v.isEmpty()).collect(Collectors.joining(" "));
    }
}
