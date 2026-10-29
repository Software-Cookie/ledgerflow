package com.ledgerflow.ledger;

import com.ledgerflow.ledger.application.LedgerService;
import com.ledgerflow.ledger.application.PostingResult;
import com.ledgerflow.ledger.domain.Direction;
import com.ledgerflow.ledger.persistence.LedgerRepository;
import com.ledgerflow.money.Money;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerServiceIT extends LedgerTestBase {

    @Autowired LedgerService ledger;
    @Autowired LedgerRepository repo;

    @Test
    void captureUpdatesRunningBalancesAndIsIdempotent() {
        String merchant = "m-" + UUID.randomUUID();
        UUID order = UUID.randomUUID();
        PostingResult first = ledger.postCapture(order, merchant, Money.of(10_000, "USD"));
        PostingResult again = ledger.postCapture(order, merchant, Money.of(10_000, "USD"));

        assertThat(first).isInstanceOf(PostingResult.Posted.class);
        assertThat(((PostingResult.Posted) first).created()).isTrue();
        assertThat(again).isEqualTo(new PostingResult.Posted(((PostingResult.Posted) first).entryId(), false));

        var account = repo.findAccount("merchant:" + merchant + ":USD").orElseThrow();
        assertThat(account.balanceMinor()).isEqualTo(9_710);
        assertThat(account.creditsMinor()).isEqualTo(9_710);
        assertThat(repo.entries(order, 10)).hasSize(1);
    }

    @Test
    void frozenMerchantIsRejectedAndNothingIsPosted() {
        String merchant = "frozen-" + UUID.randomUUID();
        ledger.postCapture(UUID.randomUUID(), merchant, Money.of(100, "USD")); // creates the account
        assertThat(ledger.setAccountStatus("merchant:" + merchant + ":USD", true)).isTrue();

        UUID order = UUID.randomUUID();
        assertThat(ledger.postCapture(order, merchant, Money.of(100, "USD")))
                .isEqualTo(new PostingResult.Rejected("MERCHANT_ACCOUNT_FROZEN"));
        assertThat(repo.entries(order, 10)).isEmpty();
        assertThat(ledger.setAccountStatus("no-such-account", true)).isFalse();
    }

    @Test
    void reversalNetsEverythingToZeroAndIsIdempotent() {
        String merchant = "rev-" + UUID.randomUUID();
        UUID order = UUID.randomUUID();
        ledger.postCapture(order, merchant, Money.of(5_000, "EUR"));
        PostingResult r1 = ledger.reverseCapture(order, "saga timeout");
        PostingResult r2 = ledger.reverseCapture(order, "saga timeout");

        assertThat(r1).isInstanceOf(PostingResult.Reversed.class);
        assertThat(((PostingResult.Reversed) r1).reversalEntryId()).isNotNull();
        assertThat(r2).isEqualTo(r1);
        assertThat(repo.findAccount("merchant:" + merchant + ":EUR").orElseThrow().balanceMinor()).isZero();
        // a reversed capture cannot be refunded
        assertThat(ledger.postRefund(order)).isEqualTo(new PostingResult.Rejected("CAPTURE_ALREADY_REVERSED"));
    }

    @Test
    void reverseBeforeCaptureLeavesATombstoneThatBlocksTheLateCapture() {
        UUID order = UUID.randomUUID();
        assertThat(ledger.reverseCapture(order, "timeout")).isEqualTo(new PostingResult.Reversed(null));
        // the original command was only delayed, not lost: it must not be applied now
        assertThat(ledger.postCapture(order, "acme", Money.of(100, "USD")))
                .isEqualTo(new PostingResult.Rejected("ORDER_ALREADY_REVERSED"));
        assertThat(repo.entries(order, 10)).isEmpty();
    }

    @Test
    void refundUsesTheCapturedFeeAndIsIdempotent() {
        String merchant = "ref-" + UUID.randomUUID();
        UUID order = UUID.randomUUID();
        assertThat(ledger.postRefund(order)).isEqualTo(new PostingResult.Rejected("NO_CAPTURE_TO_REFUND"));
        ledger.postCapture(order, merchant, Money.of(10_000, "USD"));
        PostingResult refund = ledger.postRefund(order);
        assertThat(ledger.postRefund(order)).isEqualTo(new PostingResult.Posted(((PostingResult.Posted) refund).entryId(), false));

        assertThat(repo.findAccount("merchant:" + merchant + ":USD").orElseThrow().balanceMinor()).isZero();
        var lines = repo.postingLines(((PostingResult.Posted) refund).entryId());
        assertThat(lines).anySatisfy(l -> {
            assertThat(l.account().code()).isEqualTo("refunds:USD");
            assertThat(l.direction()).isEqualTo(Direction.DEBIT);
            assertThat(l.amount()).isEqualTo(Money.of(290, "USD"));
        });
        // after a refund, a reversal is a no-op (money already returned)
        assertThat(ledger.reverseCapture(order, "late compensation"))
                .isEqualTo(new PostingResult.Reversed(((PostingResult.Posted) refund).entryId()));
    }

    @Test
    void concurrentPostingsToOneHotAccountNeverLoseAnUpdate() throws Exception {
        String merchant = "hot-" + UUID.randomUUID();
        int orders = 60;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<PostingResult>> futures = new ArrayList<>();
        for (int i = 0; i < orders; i++) {
            futures.add(pool.submit(() -> ledger.postCapture(UUID.randomUUID(), merchant, Money.of(1_000, "USD"))));
        }
        for (Future<PostingResult> f : futures) {
            assertThat(f.get()).isInstanceOf(PostingResult.Posted.class);
        }
        pool.shutdown();
        var account = repo.findAccount("merchant:" + merchant + ":USD").orElseThrow();
        assertThat(account.balanceMinor()).isEqualTo(orders * 971L);
        assertThat(repo.balanceDrift()).noneMatch(d -> d.code().contains(merchant));
        assertThat(repo.trialBalance()).allSatisfy(t -> assertThat(t.balanced()).isTrue());
    }

    @Test
    void concurrentDuplicateCommandsPostOnce() throws Exception {
        UUID order = UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Future<PostingResult>> futures = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            futures.add(pool.submit(() -> ledger.postCapture(order, "acme-dup", Money.of(700, "USD"))));
        }
        long created = 0;
        for (Future<PostingResult> f : futures) {
            if (f.get() instanceof PostingResult.Posted p && p.created()) {
                created++;
            }
        }
        pool.shutdown();
        assertThat(created).isEqualTo(1);
        assertThat(repo.entries(order, 10)).hasSize(1);
    }
}
