package com.lutzseverino.streamguard.infrastructure;

import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.GUEST;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.OPERATOR;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.OWNER;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.TWITCH;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.YOUTUBE;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.populate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.application.SessionRegistry;
import com.lutzseverino.streamguard.application.VerifiedAccountLedger;
import com.lutzseverino.streamguard.application.VerifiedAccountLedger.Result;
import com.lutzseverino.streamguard.application.VerifiedAccountStore;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class JsonVerifiedAccountStoreTest {
  @TempDir Path directory;
  private final Clock clock =
      Clock.fixed(Instant.parse("2026-07-01T10:00:00.123456Z"), ZoneOffset.UTC);

  private VerifiedAccountLedger open(VerifiedAccountStore store) {
    return new VerifiedAccountLedger(
        store, new SessionRegistry(clock), clock, Duration.ofMinutes(3));
  }

  @Test
  void roundTripPreservesIdentitiesAndGrantProvenance() {
    var ledger = open(new JsonVerifiedAccountStore(directory));
    populate(ledger);
    ledger.grant(YOUTUBE, OPERATOR, null);
    var reloaded = open(new JsonVerifiedAccountStore(directory));
    assertEquals(ledger.eligible(OWNER), reloaded.eligible(OWNER));
    assertEquals(ledger.grants(TWITCH), reloaded.grants(TWITCH));
    assertEquals(ledger.grants(YOUTUBE), reloaded.grants(YOUTUBE));
    assertEquals(OWNER, reloaded.eligible(GUEST).get(0).owner());
    assertEquals(Result.SUCCESS, reloaded.invalidate(TWITCH));
    assertTrue(open(new JsonVerifiedAccountStore(directory)).eligible(GUEST).isEmpty());
  }

  @Test
  void failedReplacementAndUnlinkLeaveCommittedStateInMemoryAndOnDisk() throws IOException {
    var disk = new JsonVerifiedAccountStore(directory);
    populate(open(disk));
    var before = disk.load();
    var failing =
        new VerifiedAccountStore() {
          int writes;

          @Override
          public Snapshot load() throws IOException {
            return disk.load();
          }

          @Override
          public void save(Snapshot snapshot) throws IOException {
            writes++;
            throw new IOException("disk full");
          }
        };
    var ledger = open(failing);
    assertEquals(
        Result.STORAGE_FAILURE,
        ledger.link(OWNER, new AccountId(StreamProviderId.TWITCH, "987"), "New"));
    assertEquals(1, failing.writes);
    assertEquals(Result.STORAGE_FAILURE, ledger.unlink(OWNER, StreamProviderId.TWITCH));
    assertEquals(2, failing.writes);
    assertEquals(OWNER, ledger.account(TWITCH).orElseThrow().owner());
    assertEquals(1, ledger.eligible(GUEST).size());
    assertEquals(before, disk.load());
  }

  @Test
  void malformedOrUnreadableFileBlocksAllMutationsAndIsUntouched() throws IOException {
    var path = directory.resolve("verified-accounts.json");
    var store = new JsonVerifiedAccountStore(directory);
    populate(open(store));
    String saved = Files.readString(path);
    for (String invalid :
        new String[] {"", "null", "{}", saved + "!", saved.substring(0, saved.length() / 2)}) {
      Files.writeString(path, invalid);
      var ledger = open(store);
      assertTrue(ledger.eligible(OWNER).isEmpty());
      assertEquals(Result.STORAGE_FAILURE, ledger.link(OWNER, TWITCH, "Alex"));
      assertEquals(Result.STORAGE_FAILURE, ledger.grant(TWITCH, GUEST, null));
      assertEquals(Result.STORAGE_FAILURE, ledger.invalidate(TWITCH));
      assertEquals(invalid, Files.readString(path));
    }
    Files.delete(path);
    Files.createDirectory(path);
    assertEquals(Result.STORAGE_FAILURE, open(store).link(OWNER, TWITCH, "Alex"));
    assertTrue(Files.isDirectory(path));
  }

  @Test
  void replacingTheSnapshotNeverEditsTheOldFileInPlace() throws IOException {
    var ledger = open(new JsonVerifiedAccountStore(directory));
    populate(ledger);
    Path file = directory.resolve("verified-accounts.json");
    String before = Files.readString(file);
    Path previous = Files.createLink(directory.resolve("previous"), file);
    assertEquals(Result.SUCCESS, ledger.invalidate(TWITCH));
    assertEquals(before, Files.readString(previous));
    assertTrue(open(new JsonVerifiedAccountStore(directory)).account(TWITCH).isEmpty());
  }

  @Test
  void aFailedMoveDiscardsTheTemporaryFileAndTheProposedOwner() throws IOException {
    var ledger = open(new JsonVerifiedAccountStore(directory));
    Path blocker = Files.createDirectory(directory.resolve("verified-accounts.json"));
    assertEquals(Result.STORAGE_FAILURE, ledger.link(OWNER, TWITCH, "Alex"));
    assertTrue(ledger.eligible(OWNER).isEmpty());
    try (var entries = Files.list(directory)) {
      assertEquals(List.of(blocker), entries.toList());
    }
  }
}
