/*
 * =============================================================================
 * Opes HealthCore SDK — MPI Repositories, CQRS Commands & Reversible Merge Service
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.mpi.service;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.opeshealth.healthcore.mpi.domain.MpiEntities.*;
import com.opeshealth.healthcore.mpi.match.FellegiSunterMatcher;
import com.opeshealth.healthcore.mpi.match.FellegiSunterMatcher.MatchCandidate;
import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService;
import com.opeshealth.healthcore.persistence.outbox.TransactionalOutboxEntity;
import com.opeshealth.healthcore.security.audit.ClinicalAudit;
import com.opeshealth.healthcore.security.crypto.PiiVaultCrypto;
import com.opeshealth.healthcore.security.tenant.FacilityContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * CQRS Command & Query service managing Patient Golden Records, AES-256-GCM National ID
 * blind-index lookups, probabilistic Fellegi-Sunter duplicate detection, and reversible merges.
 */
public class MpiCommandService {

    public interface PatientRepository extends JpaRepository<PatientAggregateEntity, UUID> {
        Optional<PatientAggregateEntity> findByIdAndFacilityId(UUID id, UUID facilityId);
        boolean existsByFacilityIdAndSurvivingPatientId(UUID facilityId, UUID survivingPatientId);
        List<PatientAggregateEntity> findByFacilityId(UUID facilityId);
        Optional<PatientAggregateEntity> findByFacilityIdAndMrn(UUID facilityId, String mrn);
        List<PatientAggregateEntity> findByIdIn(Collection<UUID> ids);
        List<PatientAggregateEntity> findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(UUID facilityId, Collection<UUID> ids);
        List<PatientAggregateEntity> findByFacilityIdAndActiveTrueOrderByUpdatedAtDesc(UUID facilityId);
        Optional<PatientAggregateEntity> findByFacilityIdAndEmailIgnoreCase(UUID facilityId, String email);
        List<PatientAggregateEntity> findAllByFacilityIdAndEmailIgnoreCase(UUID facilityId, String email);
        List<PatientAggregateEntity> findByFacilityIdAndPrimaryPhone(UUID facilityId, String primaryPhone);

        @Query("""
                SELECT p FROM PatientAggregateEntity p
                WHERE p.facilityId = :facilityId
                  AND (p.primaryPhone = :phone OR p.secondaryPhone = :phone)
                """)
        List<PatientAggregateEntity> findByFacilityAndEitherPhone(
                @Param("facilityId") UUID facilityId, @Param("phone") String phone);
        List<PatientAggregateEntity> findByFacilityIdAndFamilyNameIgnoreCaseAndBirthDate(
                UUID facilityId, String familyName, LocalDate birthDate);

        @Query("""
                SELECT p FROM PatientAggregateEntity p
                WHERE p.facilityId = :facilityId
                  AND p.goldenRecord = true
                  AND p.active = true
                  AND (LOWER(p.familyName) LIKE LOWER(CONCAT(:prefix, '%'))
                       OR LOWER(p.givenName) LIKE LOWER(CONCAT(:prefix, '%')))
                ORDER BY p.familyName ASC, p.givenName ASC
                """)
        List<PatientAggregateEntity> searchActiveGoldenByNamePrefix(
                @Param("facilityId") UUID facilityId, @Param("prefix") String prefix);
    }

    public interface PatientIdentifierRepository extends JpaRepository<PatientIdentifierEntity, UUID> {
        Optional<PatientIdentifierEntity> findByIdentifierSystemAndBlindIndex(String system, String blindIndex);

        // Project only the owning patient ID; do not hydrate the encrypted identifier.
        @Query("""
                SELECT DISTINCT i.patientId FROM PatientIdentifierEntity i
                WHERE i.identifierSystem = :system AND i.blindIndex = :blindIndex
                  AND EXISTS (
                    SELECT p.id FROM PatientAggregateEntity p
                    WHERE p.id = i.patientId AND p.facilityId = :facilityId
                  )
                """)
        List<UUID> findPatientIdsByFacilityAndIdentifier(
                @Param("facilityId") UUID facilityId, @Param("system") String system,
                @Param("blindIndex") String blindIndex);
        List<PatientIdentifierEntity> findByPatientId(UUID patientId);
        List<PatientIdentifierEntity> findByPatientIdOrderByIdentifierSystemAsc(UUID patientId);
        Optional<PatientIdentifierEntity> findFirstByPatientIdAndIdentifierSystem(UUID patientId, String identifierSystem);
    }

    public interface PatientDemographicsRepository extends JpaRepository<PatientDemographicsEntity, UUID> {
        Optional<PatientDemographicsEntity> findByPatientId(UUID patientId);
        void deleteByPatientId(UUID patientId);
    }

    public interface PatientPhoneticRepository extends JpaRepository<PatientPhoneticIndexEntity, UUID> {
        List<PatientPhoneticIndexEntity> findByFamilyMetaphoneAndBirthYearBetween(
                String familyMetaphone, int minYear, int maxYear);

        // Authorize the blocking index through its owning patient before returning any index rows.
        @Query(value = """
                SELECT ph.* FROM hc_patient_phonetics ph
                WHERE ph.family_metaphone = :familyMetaphone
                  AND ph.birth_year BETWEEN :minYear AND :maxYear
                  AND EXISTS (
                    SELECT 1 FROM hc_patients p
                    WHERE p.id = ph.patient_id AND p.facility_id = :facilityId
                  )
                """, nativeQuery = true)
        List<PatientPhoneticIndexEntity> findByFacilityAndFamilyMetaphoneAndBirthYearBetween(
                @Param("facilityId") UUID facilityId,
                @Param("familyMetaphone") String familyMetaphone,
                @Param("minYear") int minYear, @Param("maxYear") int maxYear);
    }

    public interface PatientMergeRepository extends JpaRepository<PatientMergeHistoryEntity, UUID> {
        Optional<PatientMergeHistoryEntity> findByIdAndFacilityId(UUID id, UUID facilityId);
    }

    public record RegisterPatientCommand(
            UUID facilityId,
            String mrn,
            String namePrefix,
            String familyName,
            String givenName,
            String middleName,
            LocalDate birthDate,
            String gender,
            String bloodGroup,
            String primaryPhone,
            String secondaryPhone,
            String email,
            String maritalStatusCode,
            String preferredLanguage,
            String nationalIdSystem,
            String nationalIdValue,
            String addressLine,
            String cityOrVillage,
            String district,
            String regionOrState,
            String postalCode,
            String country,
            String emergencyContactName,
            String emergencyContactPhone,
            String emergencyContactEmail,
            String emergencyRelationship
    ) {
        /** Backward-compatible constructor preserving existing 14-argument callers. */
        public RegisterPatientCommand(
                UUID facilityId,
                String mrn,
                String familyName,
                String givenName,
                LocalDate birthDate,
                String gender,
                String bloodGroup,
                String primaryPhone,
                String preferredLanguage,
                String nationalIdSystem,
                String nationalIdValue,
                String cityOrVillage,
                String emergencyContactName,
                String emergencyContactPhone) {
            this(facilityId, mrn, null, familyName, givenName, null, birthDate, gender, bloodGroup,
                    primaryPhone, null, null, null, preferredLanguage, nationalIdSystem, nationalIdValue,
                    null, cityOrVillage, null, null, null, null,
                    emergencyContactName, emergencyContactPhone, null, null);
        }
    }

    public record PatientMergedApplicationEvent(
            UUID facilityId, UUID sourcePatientId, UUID survivingPatientId, UUID mergeHistoryId) {}

    public record PatientUnmergedApplicationEvent(
            UUID facilityId, UUID sourcePatientId, UUID survivingPatientId, UUID mergeHistoryId) {}

    private final PatientRepository patientRepo;
    private final PatientIdentifierRepository identifierRepo;
    private final PatientDemographicsRepository demographicsRepo;
    private final PatientPhoneticRepository phoneticRepo;
    private final PatientMergeRepository mergeRepo;
    private final OutboxRelayService.OutboxRepository outboxRepo;
    private final ApplicationEventPublisher eventPublisher;
    private final JdbcTemplate jdbcTemplate;

    public MpiCommandService(
            PatientRepository patientRepo,
            PatientIdentifierRepository identifierRepo,
            PatientDemographicsRepository demographicsRepo,
            PatientPhoneticRepository phoneticRepo,
            PatientMergeRepository mergeRepo,
            OutboxRelayService.OutboxRepository outboxRepo,
            ApplicationEventPublisher eventPublisher) {
        this(patientRepo, identifierRepo, demographicsRepo, phoneticRepo, mergeRepo, outboxRepo, eventPublisher, null);
    }

    public MpiCommandService(
            PatientRepository patientRepo,
            PatientIdentifierRepository identifierRepo,
            PatientDemographicsRepository demographicsRepo,
            PatientPhoneticRepository phoneticRepo,
            PatientMergeRepository mergeRepo,
            OutboxRelayService.OutboxRepository outboxRepo,
            ApplicationEventPublisher eventPublisher,
            JdbcTemplate jdbcTemplate) {
        this.patientRepo = patientRepo;
        this.identifierRepo = identifierRepo;
        this.demographicsRepo = demographicsRepo;
        this.phoneticRepo = phoneticRepo;
        this.mergeRepo = mergeRepo;
        this.outboxRepo = outboxRepo;
        this.eventPublisher = eventPublisher;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    @ClinicalAudit(action = "MPI_REGISTER_PATIENT", resourceType = "Patient")
    public PatientAggregateEntity registerPatient(RegisterPatientCommand cmd) {
        UUID activeFacility = FacilityContext.getFacilityId().orElse(null);
        if (activeFacility == null || cmd == null || !activeFacility.equals(cmd.facilityId())) {
            throw new AccessDeniedException("Active facility scope required for patient registration");
        }
        PatientAggregateEntity patient = new PatientAggregateEntity();
        patient.setFacilityId(cmd.facilityId());
        patient.setMrn(cmd.mrn() != null && !cmd.mrn().isBlank()
                ? cmd.mrn()
                : "OPES-" + UUID.randomUUID());
        patient.setNamePrefix(cmd.namePrefix());
        patient.setFamilyName(cmd.familyName());
        patient.setGivenName(cmd.givenName());
        patient.setMiddleName(cmd.middleName());
        patient.setBirthDate(cmd.birthDate());
        patient.setGender(cmd.gender());
        patient.setBloodGroup(cmd.bloodGroup());
        patient.setPrimaryPhone(cmd.primaryPhone());
        patient.setSecondaryPhone(cmd.secondaryPhone());
        patient.setEmail(cmd.email());
        patient.setMaritalStatusCode(cmd.maritalStatusCode());
        patient.setPreferredLanguage(cmd.preferredLanguage() != null ? cmd.preferredLanguage() : "en");
        patient = patientRepo.save(patient);

        if (cmd.nationalIdValue() != null && !cmd.nationalIdValue().isBlank() && identifierRepo != null) {
            PatientIdentifierEntity ident = new PatientIdentifierEntity();
            ident.setPatientId(patient.getId());
            ident.setIdentifierSystem(cmd.nationalIdSystem() != null ? cmd.nationalIdSystem() : "urn:opes:national-id");
            ident.setIdentifierUse("OFFICIAL");
            ident.setTypeCode("NI");
            ident.setEncryptedValue(cmd.nationalIdValue());
            identifierRepo.save(ident);
        }

        if (demographicsRepo != null) {
            PatientDemographicsEntity demo = new PatientDemographicsEntity();
            demo.setPatientId(patient.getId());
            demo.setAddressLine(cmd.addressLine());
            demo.setCityOrVillage(cmd.cityOrVillage());
            demo.setDistrict(cmd.district());
            demo.setRegionOrState(cmd.regionOrState());
            demo.setPostalCode(cmd.postalCode());
            demo.setCountry(cmd.country());
            demo.setEmergencyContactName(cmd.emergencyContactName());
            demo.setEmergencyContactPhone(cmd.emergencyContactPhone());
            demo.setEmergencyContactEmail(cmd.emergencyContactEmail());
            demo.setEmergencyRelationship(cmd.emergencyRelationship());
            demographicsRepo.save(demo);
        }

        if (phoneticRepo != null) {
            PatientPhoneticIndexEntity phonetic = new PatientPhoneticIndexEntity();
            phonetic.setPatientId(patient.getId());
            phonetic.setFamilyMetaphone(FellegiSunterMatcher.phoneticKey(cmd.familyName()));
            phonetic.setGivenMetaphone(FellegiSunterMatcher.phoneticKey(cmd.givenName()));
            phonetic.setBirthYear(cmd.birthDate().getYear());
            phoneticRepo.save(phonetic);
        }

        if (outboxRepo != null) {
            emitOutboxEvent("Patient", patient.getId(), "PatientRegisteredEvent",
                    JsonNodeFactory.instance.objectNode()
                        .put("patientId", patient.getId().toString())
                        .put("mrn", patient.getMrn()).toString());
        }
        return patient;
    }

    @Transactional(readOnly = true)
    public Optional<PatientAggregateEntity> findByEncryptedIdentifier(String system, String plaintextId) {
        UUID facilityId = FacilityContext.getFacilityId()
                .orElseThrow(() -> new SecurityException("Facility scope required"));
        String blind = PiiVaultCrypto.blindIndex(plaintextId);
        List<UUID> ids = identifierRepo.findPatientIdsByFacilityAndIdentifier(facilityId, system, blind);
        if (ids.size() != 1 || ids.getFirst() == null) {
            return Optional.empty();
        }
        UUID id = ids.getFirst();
        return patientRepo.findByIdAndFacilityId(id, facilityId)
                .filter(p -> id.equals(p.getId()) && facilityId.equals(p.getFacilityId()))
                .flatMap(p -> {
                    UUID pointer = p.getSurvivingPatientId();
                    if (p.isGoldenRecord()) {
                        return pointer == null ? Optional.of(p) : Optional.empty();
                    }
                    if (p.isActive() || pointer == null || id.equals(pointer)) return Optional.empty();
                    return patientRepo.findByIdAndFacilityId(pointer, facilityId)
                            .filter(s -> pointer.equals(s.getId()) && facilityId.equals(s.getFacilityId())
                                    && s.isActive() && s.isGoldenRecord()
                                    && s.getSurvivingPatientId() == null);
                });
    }

    @Transactional(readOnly = true)
    public List<MatchCandidate> findProbabilisticMatches(
            String familyName, String givenName, LocalDate birthDate, String gender, String phone) {
        UUID facilityId = FacilityContext.getFacilityId()
                .orElseThrow(() -> new SecurityException("Facility scope required"));
        return findProbabilisticMatchesInFacility(facilityId, familyName, givenName, birthDate, gender, phone);
    }

    /** Facility-authorized duplicate matching for the REST boundary. */
    @Transactional(readOnly = true)
    public List<MatchCandidate> findProbabilisticMatchesInFacility(
            UUID facilityId, String familyName, String givenName, LocalDate birthDate, String gender, String phone) {
        if (facilityId == null || !FacilityContext.getFacilityId().filter(facilityId::equals).isPresent()) {
            throw new SecurityException("Facility scope required");
        }
        String blockKey = FellegiSunterMatcher.phoneticKey(familyName);
        int year = birthDate.getYear();
        List<UUID> blockIds = phoneticRepo
                .findByFacilityAndFamilyMetaphoneAndBirthYearBetween(facilityId, blockKey, year - 2, year + 2)
                .stream().map(PatientPhoneticIndexEntity::getPatientId)
                .filter(Objects::nonNull).distinct().toList();
        if (blockIds.isEmpty()) return List.of();
        Set<UUID> authorizedIds = new HashSet<>(blockIds);

        return patientRepo.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(facilityId, blockIds)
                .stream()
                .filter(c -> c != null && facilityId.equals(c.getFacilityId())
                        && authorizedIds.contains(c.getId()) && c.isActive() && c.isGoldenRecord()
                        && c.getSurvivingPatientId() == null)
                .map(c -> {
                    double score = FellegiSunterMatcher.score(familyName, givenName, birthDate, gender, phone, c);
                    return new MatchCandidate(c, score, FellegiSunterMatcher.classify(score));
                })
                .filter(mc -> mc.score() >= 0.50)
                .sorted(Comparator.comparingDouble(MatchCandidate::score).reversed())
                .toList();
    }

    /**
     * Fuzzy patient lookup leveraging PostgreSQL {@code pg_trgm} GIN trigram indexes
     * ({@code gin_trgm_ops} on {@code hc_patients}) when running on PostgreSQL 16+,
     * with a portable JPA substring fallback for MSSQL, MySQL, and H2 test suites.
     */
    @Transactional(readOnly = true)
    public List<PatientAggregateEntity> findByFacilityAndFuzzyName(UUID facilityId, String query, int limit) {
        if (facilityId == null || !FacilityContext.getFacilityId().filter(facilityId::equals).isPresent()) {
            throw new SecurityException("Facility scope required");
        }
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        String trimmed = query.trim();

        if (isPostgreSql()) {
            // A configured PostgreSQL search must not silently switch to an unbounded
            // portable scan after a query or hydration failure (including authorization failures).
            // Match literal substrings, as in the portable path; user wildcards must not widen the search.
            String likePattern = "%" + trimmed.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            List<UUID> orderedIds = jdbcTemplate.queryForList(
                    """
                    SELECT id FROM hc_patients
                    WHERE facility_id = ?
                      AND golden_record = true
                      AND active = true
                      AND surviving_patient_id IS NULL
                      AND (
                        family_name % ? OR given_name % ? OR mrn ILIKE ? ESCAPE '!'
                        OR lower(family_name) LIKE lower(?) ESCAPE '!' OR lower(given_name) LIKE lower(?) ESCAPE '!'
                      )
                    ORDER BY GREATEST(similarity(family_name, ?), similarity(given_name, ?)) DESC, updated_at DESC
                    LIMIT ?
                    """,
                    UUID.class,
                    facilityId, trimmed, trimmed, likePattern, likePattern, likePattern, trimmed, trimmed, safeLimit
            );
            if (orderedIds.isEmpty()) {
                return List.of();
            }
            Map<UUID, PatientAggregateEntity> byId = new HashMap<>();
            // Recheck scope and eligibility during hydration: state may change after SQL selection.
            for (PatientAggregateEntity p : patientRepo.findByFacilityIdAndIdInAndActiveTrueAndGoldenRecordTrue(facilityId, orderedIds)) {
                if (p != null && Objects.equals(p.getFacilityId(), facilityId) && p.isActive()
                        && p.isGoldenRecord() && p.getSurvivingPatientId() == null) {
                    byId.put(p.getId(), p);
                }
            }
            return orderedIds.stream().map(byId::get).filter(Objects::nonNull).distinct().limit(safeLimit).toList();
        }

        String needle = trimmed.toLowerCase(Locale.ROOT);
        return patientRepo.findByFacilityIdAndActiveTrueOrderByUpdatedAtDesc(facilityId).stream()
                .filter(p -> p != null && Objects.equals(p.getFacilityId(), facilityId)
                        && p.isGoldenRecord() && p.isActive() && p.getSurvivingPatientId() == null)
                .filter(p -> p.getFamilyName().toLowerCase(Locale.ROOT).contains(needle)
                        || p.getGivenName().toLowerCase(Locale.ROOT).contains(needle)
                        || p.getMrn().toLowerCase(Locale.ROOT).contains(needle))
                .limit(safeLimit)
                .toList();
    }

    private boolean isPostgreSql() {
        if (jdbcTemplate == null) {
            return false;
        }
        DataSource ds = jdbcTemplate.getDataSource();
        if (ds == null) {
            throw new org.springframework.dao.DataAccessResourceFailureException("Patient search data source unavailable");
        }
        try (Connection conn = ds.getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product == null || product.isBlank()) {
                throw new org.springframework.dao.DataAccessResourceFailureException("Patient search database product unavailable");
            }
            return product.toLowerCase(Locale.ROOT).contains("postgresql");
        } catch (java.sql.SQLException ex) {
            throw new org.springframework.dao.DataAccessResourceFailureException("Cannot identify patient search database", ex);
        }
    }

    /** Executes a reversible Golden Record merge and emits {@code PatientMergedEvent}. */
    @Transactional
    @ClinicalAudit(action = "MPI_MERGE_PATIENT", resourceType = "Patient")
    public PatientMergeHistoryEntity mergePatients(
            UUID facilityId, UUID sourceId, UUID survivingId, String mergedBy, String reason) {
        return mergePatientsInFacility(facilityId, sourceId, survivingId, mergedBy, reason);
    }

    /** Facility-authorized merge for the REST boundary. Both records must be authorized before any mutation. */
    @Transactional
    @ClinicalAudit(action = "MPI_MERGE_PATIENT", resourceType = "Patient")
    public PatientMergeHistoryEntity mergePatientsInFacility(
            UUID facilityId, UUID sourceId, UUID survivingId, String mergedBy, String reason) {
        if (facilityId == null || !FacilityContext.getFacilityId().filter(facilityId::equals).isPresent()) {
            throw new SecurityException("Facility scope required");
        }
        if (sourceId == null || survivingId == null || Objects.equals(sourceId, survivingId)) {
            throw new IllegalArgumentException("Distinct source and surviving patient IDs are required");
        }
        String actor = requireAuthenticatedMergeActor(mergedBy);
        // Reject values that cannot be persisted without losing audit evidence.
        if (actor.length() > 120 || (reason != null && reason.length() > 300)) {
            throw new IllegalArgumentException("Merge actor or reason exceeds history field capacity");
        }
        PatientAggregateEntity source = requireMergePatient(facilityId, sourceId);
        PatientAggregateEntity survivor = requireMergePatient(facilityId, survivingId);
        requireActiveGoldenMergeParticipant(source);
        requireActiveGoldenMergeParticipant(survivor);
        // Existing readers resolve a single surviving pointer; never create a second hop.
        if (patientRepo.existsByFacilityIdAndSurvivingPatientId(facilityId, sourceId)) {
            throw new IllegalStateException("Merge source already has linked patient aliases");
        }
        return persistMerge(facilityId, sourceId, survivingId, source, survivor, actor, reason);
    }

    /** A caller-provided actor is only a compatibility assertion, never an identity source. */
    private static String requireAuthenticatedMergeActor(String claimedActor) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            throw new AccessDeniedException("Authenticated merge actor required");
        }
        // Enforce the same permissions as the REST boundary for direct scoped-service callers.
        boolean mayMerge = authentication.getAuthorities().stream()
                .anyMatch(authority -> "PERM_patient:write".equals(authority.getAuthority())
                        || "PERM_facility:manage".equals(authority.getAuthority()));
        if (!mayMerge) {
            throw new AccessDeniedException("Patient merge permission required");
        }
        String actor = authentication.getName();
        if (actor == null || actor.isBlank() || !actor.equals(claimedActor)) {
            throw new AccessDeniedException("Authenticated merge actor required");
        }
        return actor;
    }

    private PatientAggregateEntity requireMergePatient(UUID facilityId, UUID patientId) {
        return patientRepo.findByIdAndFacilityId(patientId, facilityId)
                .filter(patient -> facilityId.equals(patient.getFacilityId()) && patientId.equals(patient.getId()))
                .orElseThrow(() -> new NoSuchElementException("Patient not found in facility"));
    }

    private static void requireActiveGoldenMergeParticipant(PatientAggregateEntity patient) {
        if (!patient.isActive() || !patient.isGoldenRecord() || patient.getSurvivingPatientId() != null) {
            throw new IllegalStateException("Merge requires active golden patient records without surviving pointers");
        }
    }

    private PatientMergeHistoryEntity persistMerge(UUID facilityId, UUID sourceId, UUID survivingId,
            PatientAggregateEntity source, PatientAggregateEntity survivor, String mergedBy, String reason) {
        source.setGoldenRecord(false);
        source.setActive(false);
        source.setSurvivingPatientId(survivor.getId());
        source.setUpdatedAt(Instant.now());
        patientRepo.save(source);

        PatientMergeHistoryEntity history = new PatientMergeHistoryEntity();
        history.setFacilityId(facilityId);
        history.setSourcePatientId(sourceId);
        history.setSurvivingPatientId(survivingId);
        history.setMergedBy(mergedBy);
        history.setReason(reason);
        history = mergeRepo.save(history);

        emitOutboxEvent("Patient", survivingId, "PatientMergedEvent",
                "{\"sourceId\":\"" + sourceId + "\",\"survivingId\":\"" + survivingId + "\"}");
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new PatientMergedApplicationEvent(
                    facilityId, sourceId, survivingId, history.getId()));
        }
        return history;
    }

    /** Reverses a prior patient merge and publishes {@code PatientUnmergedApplicationEvent}. */
    @Transactional
    @ClinicalAudit(action = "MPI_UNMERGE_PATIENT", resourceType = "Patient")
    public PatientMergeHistoryEntity unmergePatients(UUID mergeHistoryId, String reversedBy, String reason) {
        UUID facilityId = FacilityContext.getFacilityId()
                .orElseThrow(() -> new SecurityException("Facility scope required"));
        return unmergePatientsInFacility(facilityId, mergeHistoryId, reversedBy, reason);
    }

    /** Facility-authorized reversal: validate the history and both linked records before any mutation. */
    @Transactional
    @ClinicalAudit(action = "MPI_UNMERGE_PATIENT", resourceType = "Patient")
    public PatientMergeHistoryEntity unmergePatientsInFacility(
            UUID facilityId, UUID mergeHistoryId, String reversedBy, String reason) {
        if (facilityId == null || !FacilityContext.getFacilityId().filter(facilityId::equals).isPresent()) {
            throw new SecurityException("Facility scope required");
        }
        if (mergeHistoryId == null) {
            throw new IllegalArgumentException("Merge history ID required");
        }
        String actor = requireAuthenticatedMergeActor(reversedBy);
        PatientMergeHistoryEntity history = mergeRepo.findByIdAndFacilityId(mergeHistoryId, facilityId)
                .filter(record -> facilityId.equals(record.getFacilityId()) && mergeHistoryId.equals(record.getId()))
                .orElseThrow(() -> new NoSuchElementException("Merge history not found in facility"));
        if (history.isReversed()) {
            throw new IllegalStateException("Merge was already reversed");
        }
        UUID sourceId = history.getSourcePatientId();
        UUID survivorId = history.getSurvivingPatientId();
        if (sourceId == null || survivorId == null || sourceId.equals(survivorId)) {
            throw new IllegalStateException("Invalid merge history patient identifiers");
        }
        PatientAggregateEntity source = requireMergePatient(facilityId, sourceId);
        PatientAggregateEntity survivor = requireMergePatient(facilityId, survivorId);
        if (source.isActive() || source.isGoldenRecord() || !survivorId.equals(source.getSurvivingPatientId())) {
            throw new IllegalStateException("Merge history does not match current source state");
        }
        requireActiveGoldenMergeParticipant(survivor);
        if (formatReversalReason(history, actor, reason).length() > 300) {
            throw new IllegalArgumentException("Reversal evidence exceeds history field capacity");
        }
        return persistUnmerge(history, source, actor, reason);
    }

    private PatientMergeHistoryEntity persistUnmerge(
            PatientMergeHistoryEntity history, PatientAggregateEntity source, String reversedBy, String reason) {
        source.setGoldenRecord(true);
        source.setActive(true);
        source.setSurvivingPatientId(null);
        source.setUpdatedAt(Instant.now());
        patientRepo.save(source);

        history.setReversed(true);
        history.setReason(formatReversalReason(history, reversedBy, reason));
        history = mergeRepo.save(history);

        emitOutboxEvent("Patient", source.getId(), "PatientUnmergedEvent",
                "{\"mergeHistoryId\":\"" + history.getId() + "\",\"restoredId\":\"" + source.getId() + "\"}");
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new PatientUnmergedApplicationEvent(
                    history.getFacilityId(), source.getId(), history.getSurvivingPatientId(), history.getId()));
        }
        return history;
    }

    private static String formatReversalReason(PatientMergeHistoryEntity history, String reversedBy, String reason) {
        return (history.getReason() != null ? history.getReason() + " | REVERSED by " : "REVERSED by ")
                + reversedBy + ": " + reason;
    }

    @Transactional(readOnly = true)
    public PatientAggregateEntity resolveSurviving(PatientAggregateEntity entity) {
        UUID facilityId = FacilityContext.getFacilityId()
                .orElseThrow(() -> new SecurityException("Facility scope required"));
        if (entity == null || entity.getId() == null || !facilityId.equals(entity.getFacilityId())) {
            throw new SecurityException("Facility scope required");
        }
        // Do not trust detached caller-supplied merge pointers or patient state.
        PatientAggregateEntity source = requireMergePatient(facilityId, entity.getId());
        UUID pointer = source.getSurvivingPatientId();
        if (source.isGoldenRecord() && pointer == null) {
            return source;
        }
        if (source.isActive() || source.isGoldenRecord() || pointer == null || pointer.equals(source.getId())) {
            throw new IllegalStateException("Invalid surviving patient reference");
        }
        PatientAggregateEntity survivor = requireMergePatient(facilityId, pointer);
        requireActiveGoldenMergeParticipant(survivor);
        return survivor;
    }

    private void emitOutboxEvent(String aggType, UUID aggId, String eventType, String json) {
        TransactionalOutboxEntity evt = new TransactionalOutboxEntity();
        evt.setIdempotencyKey(aggType + ":" + eventType + ":" + aggId + ":" + evt.getId());
        evt.setFacilityId(FacilityContext.getFacilityId()
                .orElseThrow(() -> new AccessDeniedException("Active facility scope required for patient event")));
        evt.setAggregateType(aggType);
        evt.setAggregateId(aggId);
        evt.setEventType(eventType);
        evt.setPayloadJson(json);
        outboxRepo.save(evt);
    }
}
