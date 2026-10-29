package com.ledgerflow.ledger.web;

import com.ledgerflow.ledger.application.LedgerService;
import com.ledgerflow.ledger.application.ReconciliationService;
import com.ledgerflow.ledger.domain.Direction;
import com.ledgerflow.ledger.persistence.LedgerRepository;
import com.ledgerflow.ledger.persistence.LedgerRepository.AccountRow;
import com.ledgerflow.ledger.persistence.LedgerRepository.EntryRow;
import com.ledgerflow.ledger.persistence.LedgerRepository.LineRow;
import com.ledgerflow.money.Money;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Read API for the books plus operator actions (freeze an account, run reconciliation now). */
@RestController
@RequestMapping("/ledger")
public class LedgerController {

    public record AccountView(String code, String name, String type, String currency, String status,
                              long balanceMinor, long debitsMinor, long creditsMinor, String balance, Instant updatedAt) {
        static AccountView of(AccountRow a) {
            return new AccountView(a.code(), a.name(), a.type().name(), a.currency(), a.status(), a.balanceMinor(),
                    a.debitsMinor(), a.creditsMinor(), Money.of(a.balanceMinor(), a.currency()).format(), a.updatedAt());
        }
    }

    public record LineView(String account, Direction direction, long amountMinor, String currency) {
        static LineView of(LineRow l) {
            return new LineView(l.accountCode(), l.direction(), l.amountMinor(), l.currency());
        }
    }

    public record EntryView(UUID id, String externalRef, UUID orderId, String kind, UUID reversesEntryId,
                            String currency, String description, Instant createdAt, List<LineView> lines) {
    }

    private final LedgerRepository repo;
    private final LedgerService ledger;
    private final ReconciliationService reconciliation;

    public LedgerController(LedgerRepository repo, LedgerService ledger, ReconciliationService reconciliation) {
        this.repo = repo;
        this.ledger = ledger;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/accounts")
    public List<AccountView> accounts() {
        return repo.accounts().stream().map(AccountView::of).toList();
    }

    @GetMapping("/accounts/{code}/statement")
    public ResponseEntity<Map<String, Object>> statement(@PathVariable String code, @RequestParam(defaultValue = "50") int limit) {
        return repo.findAccount(code)
                .map(a -> ResponseEntity.ok(Map.<String, Object>of("account", AccountView.of(a),
                        "lines", repo.statement(code, clamp(limit)).stream().map(LineView::of).toList())))
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/accounts/{code}/freeze")
    public ResponseEntity<AccountView> freeze(@PathVariable String code) {
        return status(code, true);
    }

    @PostMapping("/accounts/{code}/unfreeze")
    public ResponseEntity<AccountView> unfreeze(@PathVariable String code) {
        return status(code, false);
    }

    private ResponseEntity<AccountView> status(String code, boolean frozen) {
        if (!ledger.setAccountStatus(code, frozen)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(AccountView.of(repo.findAccount(code).orElseThrow()));
    }

    @GetMapping("/entries")
    public List<EntryView> entries(@RequestParam(required = false) UUID orderId, @RequestParam(defaultValue = "50") int limit) {
        List<EntryRow> entries = repo.entries(orderId, clamp(limit));
        Map<UUID, List<LineRow>> lines = repo.linesFor(entries.stream().map(EntryRow::id).toList());
        return entries.stream().map(e -> new EntryView(e.id(), e.externalRef(), e.orderId(), e.kind().name(),
                e.reversesEntryId(), e.currency(), e.description(), e.createdAt(),
                lines.getOrDefault(e.id(), List.of()).stream().map(LineView::of).toList())).toList();
    }

    @GetMapping("/trial-balance")
    public List<LedgerRepository.TrialBalance> trialBalance() {
        return repo.trialBalance();
    }

    @PostMapping("/reconciliation/runs")
    public ReconciliationService.Report runReconciliation() {
        return reconciliation.run();
    }

    @GetMapping("/reconciliation/runs")
    public List<ReconciliationService.Report> runs(@RequestParam(defaultValue = "10") int limit) {
        return reconciliation.runs(clamp(limit));
    }

    @GetMapping("/reconciliation/runs/latest")
    public ResponseEntity<ReconciliationService.Report> latest() {
        return ResponseEntity.of(reconciliation.latest());
    }

    private static int clamp(int limit) {
        return Math.min(Math.max(limit, 1), 500);
    }
}
