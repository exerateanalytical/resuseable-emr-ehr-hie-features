/*
 * =============================================================================
 * Opes HealthCore SDK — Double-Entry Billing & Reconciliation Tests (FIN-001)
 * Author / Architect : Jude Nshome — Opes Health Systems
 * Email              : nshome@opesware.com
 * Website            : https://www.opeshealthsystems.com
 * Location           : Douala, Cameroon
 * =============================================================================
 */
package com.opeshealth.healthcore.uhc;

import com.opeshealth.healthcore.persistence.outbox.OutboxRelayService.OutboxRepository;
import com.opeshealth.healthcore.uhc.domain.UhcBillingEntities.LedgerEntryEntity;
import com.opeshealth.healthcore.uhc.domain.UhcBillingEntities.PatientAccountEntity;
import com.opeshealth.healthcore.uhc.domain.UhcBillingEntities.PaymentTransactionEntity;
import com.opeshealth.healthcore.uhc.service.UhcBillingService;
import com.opeshealth.healthcore.uhc.service.UhcBillingService.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class UhcBillingReconciliationTest {

    private PatientAccountRepository accountRepo;
    private LedgerEntryRepository ledgerRepo;
    private PaymentTransactionRepository txRepo;
    private UhcBillingService service;

    @BeforeEach
    void setUp() {
        accountRepo = mock(PatientAccountRepository.class);
        ledgerRepo = mock(LedgerEntryRepository.class);
        txRepo = mock(PaymentTransactionRepository.class);
        service = new UhcBillingService(
                accountRepo,
                ledgerRepo,
                mock(CbhiPolicyRepository.class),
                mock(InsuranceClaimRepository.class),
                txRepo,
                mock(UhcVoucherRepository.class),
                mock(OutboxRepository.class),
                List.of(new MtnMomoAdapter(), new OrangeMoneyAdapter()));
    }

    @Test
    void rejectsUnbalancedDoubleEntryJournalAndMixedCurrencies() {
        UUID acctId = UUID.randomUUID();
        IllegalStateException unbalanced = assertThrows(IllegalStateException.class, () ->
                service.postBalancedJournal(List.of(
                        new JournalPostingLine(acctId, UhcBillingService.GL_PATIENT_AR, "DEBIT", 5000, "XAF", "INV-1", "Consult"),
                        new JournalPostingLine(acctId, UhcBillingService.GL_CLINICAL_REVENUE, "CREDIT", 4500, "XAF", "INV-1", "Short credit")
                )));
        assertTrue(unbalanced.getMessage().contains("Unbalanced double-entry journal rejected"));
        verifyNoInteractions(ledgerRepo);

        IllegalArgumentException mixedCurrency = assertThrows(IllegalArgumentException.class, () ->
                service.postBalancedJournal(List.of(
                        new JournalPostingLine(acctId, UhcBillingService.GL_PATIENT_AR, "DEBIT", 5000, "XAF", "INV-2", "Consult"),
                        new JournalPostingLine(acctId, UhcBillingService.GL_CLINICAL_REVENUE, "CREDIT", 5000, "USD", "INV-2", "Wrong currency")
                )));
        assertTrue(mixedCurrency.getMessage().contains("Multi-currency mismatch"));
        verifyNoInteractions(ledgerRepo);
    }

    @Test
    void signedSettlementRetryRejectsConflictingIdentityBeforeAnyAdditionalWrite() {
        UUID accountId = UUID.randomUUID();
        PatientAccountEntity account = new PatientAccountEntity();
        account.setFacilityId(UUID.randomUUID());
        account.setPatientId(UUID.randomUUID());
        account.setCurrency("XAF");
        account.setBalanceMinor(15000L);
        UUID actualAccountId = account.getId();

        List<LedgerEntryEntity> postings = new ArrayList<>();
        Map<String, PaymentTransactionEntity> receipts = new HashMap<>();
        when(accountRepo.findById(actualAccountId)).thenReturn(Optional.of(account));
        when(accountRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(ledgerRepo.save(any())).thenAnswer(inv -> {
            LedgerEntryEntity entry = inv.getArgument(0);
            postings.add(entry);
            return entry;
        });
        when(txRepo.findByProviderCodeAndExternalTxRef(anyString(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(receipts.get(inv.getArgument(0) + "|" + inv.getArgument(1))));
        when(txRepo.save(any())).thenAnswer(inv -> {
            PaymentTransactionEntity entry = inv.getArgument(0);
            assertNull(receipts.putIfAbsent(entry.getProviderCode() + "|" + entry.getExternalTxRef(), entry),
                    "A retry must not persist another settlement");
            return entry;
        });

        // Locally generated synthetic key; no actual provider connection or credentials.
        String syntheticKey = UUID.randomUUID().toString();
        String body = "{\"tx\":\"SYN-TX-1\"}";
        String signature = UhcBillingService.computeHmacSha256(body, syntheticKey);
        assertThrows(SecurityException.class, () -> service.settleMobileMoneyWebhook(
                "UNKNOWN", actualAccountId, "SYN-TX-1", 5000, "XAF", body, signature, syntheticKey));
        assertThrows(SecurityException.class, () -> service.settleMobileMoneyWebhook(
                "MTN_MOMO", actualAccountId, "SYN-TX-1", 5000, "XAF", body + " ", signature, syntheticKey));
        verifyNoInteractions(accountRepo, ledgerRepo, txRepo);

        PaymentTransactionEntity first = service.settleMobileMoneyWebhook(
                "MTN_MOMO", actualAccountId, "SYN-TX-1", 5000, "XAF", body, signature, syntheticKey);
        PaymentTransactionEntity retry = service.settleMobileMoneyWebhook(
                " mtn_momo ", actualAccountId, " SYN-TX-1 ", 5000, " xaf ", body, signature, syntheticKey);
        assertEquals(first.getId(), retry.getId());

        // All conflicts use the same authenticated provider reference. No existing receipt may be
        // disclosed as a successful replay for a different account, amount or currency.
        assertThrows(IllegalStateException.class, () -> service.settleMobileMoneyWebhook(
                "MTN_MOMO", accountId, "SYN-TX-1", 5000, "XAF", body, signature, syntheticKey));
        assertThrows(IllegalStateException.class, () -> service.settleMobileMoneyWebhook(
                "MTN_MOMO", actualAccountId, "SYN-TX-1", 5001, "XAF", body, signature, syntheticKey));
        assertThrows(IllegalStateException.class, () -> service.settleMobileMoneyWebhook(
                "MTN_MOMO", actualAccountId, "SYN-TX-1", 5000, "USD", body, signature, syntheticKey));
        // An invalid signature cannot retrieve even an already-settled reference.
        assertThrows(SecurityException.class, () -> service.settleMobileMoneyWebhook(
                "MTN_MOMO", actualAccountId, "SYN-TX-1", 5000, "XAF", body + " ", signature, syntheticKey));

        assertEquals(10000L, account.getBalanceMinor());
        assertEquals(1, receipts.size());
        assertEquals(actualAccountId, first.getAccountId());
        assertEquals(5000L, first.getAmountMinor());
        assertEquals("XAF", first.getCurrency());
        assertEquals(2, postings.size());
        assertEquals(postings.get(0).getJournalBatchId(), postings.get(1).getJournalBatchId());
        assertEquals("DEBIT", postings.get(0).getEntryType());
        assertEquals(UhcBillingService.GL_MOBILE_MONEY_CLEARING, postings.get(0).getAccountCode());
        assertEquals("CREDIT", postings.get(1).getEntryType());
        assertEquals(UhcBillingService.GL_PATIENT_AR, postings.get(1).getAccountCode());
        assertTrue(postings.stream().allMatch(e -> e.getAccountId().equals(actualAccountId)
                && e.getAmountMinor() == 5000L && "XAF".equals(e.getCurrency())));
        verify(accountRepo, times(1)).findById(actualAccountId);
        verify(accountRepo, times(1)).save(account);
        verify(ledgerRepo, times(2)).save(any(LedgerEntryEntity.class));
        verify(txRepo, times(1)).save(any(PaymentTransactionEntity.class));
        verify(txRepo, times(5)).findByProviderCodeAndExternalTxRef("MTN_MOMO", "SYN-TX-1");
    }

    @Test
    void postsBalancedChargeReversalAndGeneratesReconciliationReport() {
        UUID facilityId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        List<LedgerEntryEntity> savedEntries = new ArrayList<>();
        Map<UUID, PatientAccountEntity> accounts = new HashMap<>();

        when(accountRepo.findByFacilityIdAndPatientId(facilityId, patientId))
                .thenAnswer(inv -> accounts.values().stream().findFirst());
        when(accountRepo.findById(any())).thenAnswer(inv -> Optional.ofNullable(accounts.get(inv.getArgument(0))));
        when(accountRepo.save(any())).thenAnswer(inv -> {
            PatientAccountEntity a = inv.getArgument(0);
            accounts.put(a.getId(), a);
            return a;
        });
        when(ledgerRepo.save(any())).thenAnswer(inv -> {
            LedgerEntryEntity e = inv.getArgument(0);
            savedEntries.add(e);
            return e;
        });
        when(ledgerRepo.findByJournalBatchId(any())).thenAnswer(inv -> {
            UUID batchId = inv.getArgument(0);
            return savedEntries.stream().filter(e -> batchId.equals(e.getJournalBatchId())).toList();
        });
        when(ledgerRepo.findByAccountIdOrderByPostedAtAsc(any())).thenAnswer(inv -> savedEntries);

        LedgerEntryEntity charge = service.postCharge(facilityId, patientId, 15000L, "XAF", "INV-2026-01", "Lab panel");
        assertEquals(2, savedEntries.size());

        List<LedgerEntryEntity> reversals = service.reverseJournalBatch(charge.getJournalBatchId(), "Duplicate invoice");
        assertEquals(2, reversals.size());

        AccountReconciliationReport report = service.generateAccountReconciliationReport(facilityId, patientId);
        assertTrue(report.doubleEntryBalanced());
        assertEquals(30000L, report.totalDebitsMinor());
        assertEquals(30000L, report.totalCreditsMinor());
        assertEquals(0L, report.accountBalanceMinor());
        assertEquals(4, report.entryCount());
    }
}
