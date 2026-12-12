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
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dead-Letter Queue (**DLQ**) &amp; Outbound Integration Replay Management Service for
 * FHIR Subscription Webhooks, HL7v2 MLLP Channels, Transactional Outbox Events,
 * Federated XCA Calls, and Patient Messaging Gateways.
 *
 * @author Jude Nshome — Opes Health Systems (nshome@opesware.com)
 */
@Service
public class IntegrationDlqReplayService {

    public enum IntegrationChannelType {
        FHIR_SUBSCRIPTION_WEBHOOK,
        HL7V2_MLLP,
        TRANSACTIONAL_OUTBOX,
        XCA_FEDERATION,
        MESSAGING_GATEWAY
    }

    public record RecordDeadLetterRequest(
            UUID facilityId,
            IntegrationChannelType channelType,
            String destinationEndpoint,
            String resourceType,
            String resourceId,
            String correlationId,
            String payloadBody,
            int httpStatusOrErrorCode,
            String errorDiagnostic
    ) {}

    public record DeadLetterEntry(
            UUID dlqId,
            UUID facilityId,
            IntegrationChannelType channelType,
            String destinationEndpoint,
            String resourceType,
            String resourceId,
            String correlationId,
            String payloadBody,
            int httpStatusOrErrorCode,
            String errorDiagnostic,
            String status,
            int replayAttempts,
            Instant failedAt,
            Instant lastReplayedAt,
            String resolvedBy
    ) {}

    public record BulkReplaySummary(
            IntegrationChannelType channelFilter,
            int attemptedCount,
            int succeededCount,
            int failedCount,
            List<UUID> replayedDlqIds,
            Instant executedAt
    ) {}

    private final Map<UUID, DeadLetterEntry> dlqEntriesById = new ConcurrentHashMap<>();

    @Autowired
    public IntegrationDlqReplayService(@Autowired(required = false) FhirAuditLoggingService fhirAuditLoggingService) {
        // Retain constructor compatibility; no transport receipt is available to audit as delivered.
    }

    public IntegrationDlqReplayService() {
        this(null);
    }

    /**
     * Captures a failed outbound integration delivery into the Dead-Letter Queue for inspection and replay.
     */
    @ClinicalAudit(action = "DLQ_CAPTURE_FAILED_EVENT", resourceType = "OperationOutcome")
    public DeadLetterEntry recordDeadLetter(RecordDeadLetterRequest request) {
        if (request == null || request.channelType() == null || request.destinationEndpoint() == null) {
            throw new IllegalArgumentException("RecordDeadLetterRequest with channelType and destinationEndpoint is required");
        }
        UUID dlqId = UUID.randomUUID();
        UUID facilityId = requireFacility(request.facilityId());
        DeadLetterEntry entry = new DeadLetterEntry(
                dlqId,
                facilityId,
                request.channelType(),
                request.destinationEndpoint().trim(),
                request.resourceType() != null ? request.resourceType().trim() : "Resource",
                request.resourceId(),
                request.correlationId() != null ? request.correlationId().trim() : UUID.randomUUID().toString(),
                request.payloadBody() != null ? request.payloadBody() : "{}",
                request.httpStatusOrErrorCode(),
                request.errorDiagnostic() != null ? request.errorDiagnostic().trim() : "Delivery timeout",
                "DEAD_LETTER_OPEN",
                0,
                Instant.now(),
                null,
                null
        );
        dlqEntriesById.put(dlqId, entry);
        return entry;
    }

    private UUID requireFacility(UUID requested) {
        UUID active = FacilityContext.getFacilityId().orElseThrow(() ->
                new AccessDeniedException("Active facility context required for DLQ access"));
        if (requested != null && !active.equals(requested)) {
            throw new AccessDeniedException("Requested facility does not match active facility context");
        }
        return active;
    }

    public List<DeadLetterEntry> listDeadLetters(IntegrationChannelType channelType, String status) {
        UUID facility = requireFacility(null);
        return dlqEntriesById.values().stream()
                .filter(e -> facility.equals(e.facilityId()))
                .filter(e -> channelType == null || e.channelType() == channelType)
                .filter(e -> status == null || status.isBlank() || status.trim().equalsIgnoreCase(e.status()))
                .sorted(Comparator.comparing(DeadLetterEntry::failedAt).reversed())
                .toList();
    }

    public DeadLetterEntry getDeadLetter(UUID dlqId) {
        UUID facility = requireFacility(null);
        DeadLetterEntry entry = dlqId == null ? null : dlqEntriesById.get(dlqId);
        if (entry == null || !facility.equals(entry.facilityId())) {
            throw new NoSuchElementException("Dead-Letter Queue entry not found: " + dlqId);
        }
        return entry;
    }

    /**
     * Rejects replay until a verified transport can produce an actual delivery receipt.
     */
    @ClinicalAudit(action = "DLQ_REPLAY_SINGLE", resourceType = "OperationOutcome")
    public DeadLetterEntry replayDeadLetter(UUID dlqId, String operatorId) {
        getDeadLetter(dlqId); // Enforce scope before reporting transport availability.
        throw replayUnavailable();
    }

    /**
     * Rejects bulk replay until a verified transport is available.
     */
    @ClinicalAudit(action = "DLQ_REPLAY_BULK", resourceType = "OperationOutcome")
    public BulkReplaySummary bulkReplayOpenDeadLetters(IntegrationChannelType channelType, String operatorId) {
        requireFacility(null);
        throw replayUnavailable();
    }

    private ResponseStatusException replayUnavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Verified integration replay transport unavailable; original failure retained");
    }

    /**
     * Marks a Dead-Letter Queue entry as resolved/purged without redelivery.
     */
    public DeadLetterEntry resolveWithoutReplay(UUID dlqId, String operatorId, String resolutionNote) {
        DeadLetterEntry existing = getDeadLetter(dlqId);
        String actor = (operatorId != null && !operatorId.isBlank()) ? operatorId.trim() : "ops.admin";
        DeadLetterEntry resolved = new DeadLetterEntry(
                existing.dlqId(),
                existing.facilityId(),
                existing.channelType(),
                existing.destinationEndpoint(),
                existing.resourceType(),
                existing.resourceId(),
                existing.correlationId(),
                existing.payloadBody(),
                existing.httpStatusOrErrorCode(),
                resolutionNote != null ? resolutionNote.trim() : "Dismissed by operator",
                "RESOLVED_DISMISSED",
                existing.replayAttempts(),
                existing.failedAt(),
                existing.lastReplayedAt(),
                actor
        );
        dlqEntriesById.put(dlqId, resolved);
        return resolved;
    }

    public Map<String, Object> getDlqHealthSummary() {
        List<DeadLetterEntry> scoped = listDeadLetters(null, null);
        long open = scoped.stream().filter(e -> "DEAD_LETTER_OPEN".equals(e.status())).count();
        long replayed = scoped.stream().filter(e -> "REPLAYED_DELIVERED".equals(e.status())).count();
        long dismissed = scoped.stream().filter(e -> "RESOLVED_DISMISSED".equals(e.status())).count();
        return Map.of(
                "totalTracked", scoped.size(),
                "openDeadLetters", open,
                "replayedDelivered", replayed,
                "resolvedDismissed", dismissed,
                "circuitBreakerState", "UNKNOWN_TRANSPORT_UNAVAILABLE"
        );
    }
}
