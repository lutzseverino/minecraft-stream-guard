package com.lutzseverino.streamguard.application;

import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.GUEST;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.OPERATOR;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.OWNER;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.TWITCH;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.YOUTUBE;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.populate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.application.VerifiedAccountLedger.Result;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

final class VerifiedAccountLedgerTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-07-01T10:00:00Z"), ZoneOffset.UTC);
  private final AccountId replacement = new AccountId(StreamProviderId.TWITCH, "456");
  private final VerifiedAccountLedger ledger =
      new VerifiedAccountLedger(
          new MemoryStore(), new SessionRegistry(CLOCK), CLOCK, Duration.ofMinutes(3));

  @Test
  void linksByStableIdentityAndNeverTransfersATakenAccount() {
    assertEquals(Result.SUCCESS, ledger.link(OWNER, TWITCH, "First"));
    assertEquals(Result.SUCCESS, ledger.link(OWNER, TWITCH, "Renamed"));
    assertEquals(Result.TAKEN, ledger.link(GUEST, TWITCH, "First"));
    var account = ledger.account(TWITCH).orElseThrow();
    assertEquals(OWNER, account.owner());
    assertEquals("Renamed", account.displayName());
    assertEquals(CLOCK.instant(), account.verifiedAt());
    assertTrue(ledger.eligible(GUEST).isEmpty());
  }

  @Test
  void grantNeedsAnOwnerAndNeverChangesWhoOwnsTheAccount() {
    assertEquals(Result.NOT_FOUND, ledger.grant(TWITCH, GUEST, null));
    populate(ledger);
    var grant = ledger.grants(TWITCH).get(0);
    assertEquals(TWITCH, grant.account());
    assertEquals(GUEST, grant.player());
    assertEquals(OPERATOR, grant.grantedBy());
    assertEquals(CLOCK.instant(), grant.grantedAt());
    assertEquals(OWNER, ledger.eligible(GUEST).get(0).owner());
    assertEquals(Result.NOT_FOUND, ledger.unlink(GUEST, StreamProviderId.TWITCH));
    assertEquals(Result.SUCCESS, ledger.removeGrant(TWITCH, GUEST, OPERATOR));
    assertTrue(ledger.eligible(GUEST).isEmpty());
    assertEquals(2, ledger.eligible(OWNER).size());
    assertEquals(Result.SUCCESS, ledger.grant(TWITCH, GUEST, null));
    assertNull(ledger.grants(TWITCH).get(0).grantedBy());
  }

  @Test
  void replacementDropsGrantsButLeavesOtherProvidersAndTakenLeavesEverythingIntact() {
    populate(ledger);
    ledger.link(GUEST, replacement, "Alex");
    assertEquals(Result.TAKEN, ledger.link(OWNER, replacement, "Alex"));
    assertEquals(1, ledger.grants(TWITCH).size());
    assertEquals(2, ledger.eligible(OWNER).size());
    ledger.unlink(GUEST, StreamProviderId.TWITCH);
    assertEquals(Result.SUCCESS, ledger.link(OWNER, replacement, "Other"));
    assertTrue(ledger.eligible(GUEST).isEmpty());
    assertTrue(ledger.account(TWITCH).isEmpty());
    assertEquals(OWNER, ledger.account(YOUTUBE).orElseThrow().owner());
    assertEquals(Result.SUCCESS, ledger.link(OPERATOR, TWITCH, "New owner"));
    assertTrue(ledger.grants(TWITCH).isEmpty());
  }

  @Test
  void concurrentProofsHaveExactlyOneWinner() throws Exception {
    var results =
        race(() -> ledger.link(OWNER, TWITCH, "Alex"), () -> ledger.link(GUEST, TWITCH, "Alex"));
    assertTrue(results.containsAll(List.of(Result.SUCCESS, Result.TAKEN)));
    assertEquals(1, ledger.eligible(OWNER).size() + ledger.eligible(GUEST).size());
  }

  @Test
  void concurrentReplacementsKeepJustOneAccountAndDropOldGrants() throws Exception {
    populate(ledger);
    var third = new AccountId(StreamProviderId.TWITCH, "789");
    assertEquals(
        List.of(Result.SUCCESS, Result.SUCCESS),
        race(() -> ledger.link(OWNER, replacement, "One"), () -> ledger.link(OWNER, third, "Two")));
    assertTrue(ledger.account(TWITCH).isEmpty());
    assertTrue(ledger.eligible(GUEST).isEmpty());
    assertEquals(2, ledger.eligible(OWNER).size());
    assertTrue(ledger.account(third).isPresent() ^ ledger.account(replacement).isPresent());
  }

  private static List<Result> race(Callable<Result> first, Callable<Result> second)
      throws Exception {
    var pool = Executors.newFixedThreadPool(2);
    var start = new CyclicBarrier(2);
    try {
      var a =
          pool.submit(
              () -> {
                start.await();
                return first.call();
              });
      var b =
          pool.submit(
              () -> {
                start.await();
                return second.call();
              });
      return List.of(a.get(), b.get());
    } finally {
      pool.shutdownNow();
    }
  }

  private static final class MemoryStore implements VerifiedAccountStore {
    private Snapshot data = Snapshot.empty();

    @Override
    public Snapshot load() {
      return data;
    }

    @Override
    public void save(Snapshot snapshot) {
      data = snapshot;
    }
  }
}
