/*
 * Copyright (c) 2026 Opes Health Systems (https://www.opeshealthsystems.com)
 *
 * Author: Jude Nshome — Opes Health Systems
 * Email: nshome@opesware.com
 * Organization: Opes Health Systems, Douala, Cameroon
 *
 * Licensed under the Opes HealthCore Enterprise SDK License.
 */
package com.opeshealth.healthcore.quickstart.service;

import com.opeshealth.healthcore.security.audit.ClinicalAudit;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Omnichannel Patient Messaging, Multilingual Recall &amp; USSD Interactive Engagement Engine
 * aligned with HL7 FHIR R4 {@code CommunicationRequest} and {@code Communication}.
 *
 * <p>Supports {@code SMS}, {@code WHATSAPP}, {@code USSD}, {@code PUSH}, and {@code EMAIL}
 * channel types and bilingual English/French templates (Appointment Reminders, Lab Ready,
 * EPI Immunization Recall, Medication Adherence, Maternal ANC Follow-Up), patient opt-in/opt-out
 * preferences and generic USSD session menus. Dispatch, receipt processing and authoritative history
 * are unavailable until verified integrations are implemented.</p>
 *
 * @author Jude Nshome — Opes Health Systems (nshome@opesware.com)
 */
@Service
public class PatientMessagingService {

    public enum MessagingChannel {
        SMS,
        WHATSAPP,
        USSD,
        PUSH,
        EMAIL
    }

    public enum MessageTemplateCode {
        APPOINTMENT_REMINDER,
        LAB_RESULT_READY,
        EPI_IMMUNIZATION_RECALL,
        MEDICATION_ADHERENCE,
        MATERNAL_ANC_FOLLOWUP,
        CRITICAL_FOLLOWUP_ALERT
    }

    public record PatientMessagingPreference(
            UUID patientId,
            String preferredLanguage,
            MessagingChannel preferredChannel,
            String phoneNumberE164,
            boolean optedOut,
            Set<MessagingChannel> allowedChannels,
            Instant updatedAt
    ) {}

    public record SendPatientMessageRequest(
            UUID facilityId,
            UUID patientId,
            MessagingChannel channel,
            MessageTemplateCode templateCode,
            String language,
            String recipientAddress,
            Map<String, String> templateVariables,
            String customMessageBody,
            boolean criticalClinicalOverride
    ) {}

    public record FhirCommunicationRecord(
            UUID communicationId,
            UUID facilityId,
            UUID patientId,
            MessagingChannel channel,
            MessageTemplateCode templateCode,
            String language,
            String recipientAddress,
            String renderedBody,
            String deliveryStatus,
            String providerReceiptId,
            String fhirCommunicationJson,
            Instant sentAt,
            Instant deliveredAt
    ) {}

    public record UssdSessionRequest(
            String sessionId,
            String phoneNumberE164,
            String userInput
    ) {}

    public record UssdSessionResponse(
            String sessionId,
            String menuText,
            boolean endSession
    ) {}

    private record PreferenceKey(UUID facilityId, UUID patientId) {}
    private final Map<PreferenceKey, PatientMessagingPreference> preferencesByPatient = new ConcurrentHashMap<>();

    @Autowired
    public PatientMessagingService(@Autowired(required = false) FhirAuditLoggingService fhirAuditLoggingService) {
        // Retain constructor compatibility; no delivery evidence is created by this service.
    }

    public PatientMessagingService() {
        this(null);
    }

    public PatientMessagingPreference upsertPatientPreference(PatientMessagingPreference preference) {
        if (preference == null || preference.patientId() == null) {
            throw new IllegalArgumentException("PatientMessagingPreference with patientId is required");
        }
        UUID facility = requireFacility(null);
        PatientMessagingPreference normalized = new PatientMessagingPreference(
                preference.patientId(),
                preference.preferredLanguage() != null ? preference.preferredLanguage().trim().toLowerCase(Locale.ROOT) : "en",
                preference.preferredChannel() != null ? preference.preferredChannel() : MessagingChannel.SMS,
                preference.phoneNumberE164(),
                preference.optedOut(),
                preference.allowedChannels() != null
                        ? Set.copyOf(preference.allowedChannels())
                        : Set.of(),
                Instant.now()
        );
        preferencesByPatient.put(new PreferenceKey(facility, normalized.patientId()), normalized);
        return normalized;
    }

    private static UUID requireFacility(UUID requested) {
        UUID active = FacilityContext.getFacilityId().orElseThrow(
                () -> new AccessDeniedException("Active facility context required"));
        if (requested != null && !active.equals(requested)) {
            throw new AccessDeniedException("Requested facility does not match active facility context");
        }
        return active;
    }

    /**
     * No authenticated transport or durable receipt store is configured here.
     * Never manufacture a sent Communication, provider receipt or successful audit.
     */
    @ClinicalAudit(action = "FHIR_COMMUNICATION_SEND", resourceType = "Communication")
    public FhirCommunicationRecord sendPatientMessage(SendPatientMessageRequest request) {
        if (request == null || request.patientId() == null) {
            throw new IllegalArgumentException("SendPatientMessageRequest with patientId is required");
        }
        requireFacility(request.facilityId());
        throw new IllegalStateException("Verified patient messaging transport unavailable");
    }

    public FhirCommunicationRecord updateDeliveryStatus(UUID communicationId, String newStatus) {
        requireFacility(null);
        throw new IllegalStateException("Authenticated provider receipt processing unavailable");
    }

    public List<FhirCommunicationRecord> listPatientMessages(UUID patientId) {
        requireFacility(null);
        throw new IllegalStateException("Authoritative communication history unavailable");
    }

    /**
     * Handles interactive USSD menu sessions (e.g., {@code *123#}) for feature-phone patients
     * checking appointments, lab readiness, or immunization schedules without internet access.
     */
    public UssdSessionResponse handleUssdMenuInteraction(UssdSessionRequest request) {
        if (request == null || request.sessionId() == null || request.sessionId().isBlank()) {
            throw new IllegalArgumentException("UssdSessionRequest with sessionId is required");
        }
        String input = request.userInput() != null ? request.userInput().trim() : "";
        return switch (input) {
            case "" -> new UssdSessionResponse(
                    request.sessionId(),
                    "CON Opes HealthCore Patient Portal\n1. Next Appointment\n2. Lab Result Status\n3. Immunization Schedule\n4. Opt-out Reminders",
                    false
            );
            case "1", "2", "3", "4" -> new UssdSessionResponse(
                    request.sessionId(),
                    "END Verified patient service unavailable. Contact your facility.",
                    true
            );
            default -> new UssdSessionResponse(
                    request.sessionId(),
                    "END Invalid selection. Dial again to access Opes HealthCore.",
                    true
            );
        };
    }

    static String renderTemplate(
            MessageTemplateCode templateCode,
            String lang,
            Map<String, String> vars) {
        boolean fr = "fr".equalsIgnoreCase(lang);
        Map<String, String> v = vars != null ? vars : Map.of();
        String date = v.getOrDefault("date", "tomorrow at 09:00");
        String facility = v.getOrDefault("facility", "Opes HealthCore Clinic");
        String vaccine = v.getOrDefault("vaccine", "Pentavalent-3");
        MessageTemplateCode code = templateCode != null ? templateCode : MessageTemplateCode.APPOINTMENT_REMINDER;

        return switch (code) {
            case APPOINTMENT_REMINDER -> fr
                    ? "Rappel de rendez-vous a " + facility + " prevu le " + date + ". Presentez votre carte sante."
                    : "Appointment reminder at " + facility + " scheduled for " + date + ". Please bring your Health Card.";
            case LAB_RESULT_READY -> fr
                    ? "Vos resultats de laboratoire sont disponibles a " + facility + ". Veuillez consulter votre medecin."
                    : "Your laboratory results are ready at " + facility + ". Please follow up with your clinician.";
            case EPI_IMMUNIZATION_RECALL -> fr
                    ? "Rappel de vaccination PEV (" + vaccine + ") a " + facility + " le " + date + "."
                    : "EPI Immunization Recall: " + vaccine + " dose is due at " + facility + " on " + date + ".";
            case MEDICATION_ADHERENCE -> fr
                    ? "Rappel de prise de traitement quotidien. Contactez " + facility + " en cas d'effet secondaire."
                    : "Daily medication adherence reminder. Contact " + facility + " if you experience side effects.";
            case MATERNAL_ANC_FOLLOWUP -> fr
                    ? "Rappel de consultation prenatale (CPN) a " + facility + " le " + date + "."
                    : "Maternal Antenatal Care (ANC) follow-up reminder at " + facility + " on " + date + ".";
            case CRITICAL_FOLLOWUP_ALERT -> fr
                    ? "ALERTE CLINIQUE URGENTE: Veuillez contacter immediatement " + facility + "."
                    : "URGENT CLINICAL ALERT: Please contact " + facility + " immediately regarding your care.";
        };
    }
}
