package com.opeshealth.healthcore.publichealth.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** A locally approved schedule provider. Return reviewRequired for unknown or incomplete histories. */
@FunctionalInterface
public interface ImmunizationForecastPolicy {
    record Dose(UUID facilityId, UUID patientId, String productCode, int doseNumber, Instant administeredAt) {}

    enum Status { DUE, SERIES_COMPLETE, REVIEW_REQUIRED }

    record Forecast(Status status, LocalDate nextDueDate, String scheduleVersion) {
        public Forecast {
            Objects.requireNonNull(status, "status");
            if ((status == Status.DUE) != (nextDueDate != null)) {
                throw new IllegalArgumentException("Only a due forecast has a due date");
            }
            if (status != Status.REVIEW_REQUIRED && (scheduleVersion == null || scheduleVersion.isBlank())) {
                throw new IllegalArgumentException("Approved schedule version required");
            }
            if (scheduleVersion != null && (scheduleVersion.isBlank() || scheduleVersion.length() > 128)) {
                throw new IllegalArgumentException("Invalid schedule version");
            }
        }

        public static Forecast reviewRequired() {
            return new Forecast(Status.REVIEW_REQUIRED, null, null);
        }
    }

    /** Expected when approved schedule data cannot be consulted. The dose still needs to be recorded. */
    class ScheduleUnavailableException extends Exception {
        public ScheduleUnavailableException(String message) { super(message); }
    }

    Forecast forecast(Dose dose) throws ScheduleUnavailableException;
}
