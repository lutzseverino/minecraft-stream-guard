package com.lutzseverino.streamguard.application;

import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.GUEST;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.OPERATOR;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.OWNER;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.TWITCH;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.YOUTUBE;
import static com.lutzseverino.streamguard.application.VerifiedAccountsFixture.populate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.GateState;
import com.lutzseverino.streamguard.domain.GuardedAction;
import com.lutzseverino.streamguard.domain.StreamGuardPolicy;
import com.lutzseverino.streamguard.domain.StreamLink;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.infrastructure.JsonVerifiedAccountStore;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class OwnershipModeTest {
  private static final Instant NOW = Instant.parse("2026-07-01T10:00:00Z");
  private static final Duration AGE = Duration.ofMinutes(5);
  private static final StreamGuardPolicy POLICY =
      new StreamGuardPolicy(EnumSet.allOf(GuardedAction.class), Duration.ZERO, AGE);
  @TempDir Path directory;
  private Clock clock;
  private SessionRegistry sessions;
  private final Set<UUID> authenticated = new HashSet<>(List.of(OWNER, GUEST, OPERATOR));
  private final InMemoryRepository players = new InMemoryRepository(Map.of());
  private VerifiedAccountLedger ledger;
  private EffectiveAccess access;
  private AccessService guard;
  private StreamService streams;
  private StreamVerificationProvider provider =
      link -> VerificationResult.live(link.providerId(), "live");

  @BeforeEach
  void start() {
    open(NOW);
  }

  private void open(Instant instant) {
    clock = Clock.fixed(instant, ZoneOffset.UTC);
    sessions = new SessionRegistry(clock);
    ledger =
        new VerifiedAccountLedger(
            new JsonVerifiedAccountStore(directory), authenticated::contains, clock, AGE);
    mode(true);
  }

  private void mode(boolean enabled) {
    access = new EffectiveAccess(players, enabled, ledger);
    guard = new AccessService(access, sessions, POLICY, clock);
    streams = new StreamService(access, provider, (id, value) -> value.trim(), clock);
  }

  private boolean allowed(UUID player) {
    return guard.decide(player, "Name", GuardedAction.BLOCK_BREAK, false).allowed();
  }

  private GateState gate(UUID player) {
    return guard.gateState(player, "Name", false);
  }

  private LiveFeedService feed(StreamMetadataProvider metadata) {
    return new LiveFeedService(access, metadata, clock, AGE);
  }

  @Test
  void onlyNominatedModeAcceptsAndUsesNominations() {
    mode(false);
    streams.link(OWNER, "Owner", StreamProviderId.TWITCH, " 123 ");
    assertTrue(streams.verify(OWNER, "Owner").live());
    assertTrue(allowed(OWNER));
    assertEquals(GateState.VERIFIED, gate(OWNER));
    var audience = List.of(new LiveFeedPlayer(OWNER, "Owner"));
    assertEquals(
        "123", feed(StreamMetadataProvider.none()).snapshot(audience).streamers().get(0).channel());
    mode(true);
    assertFalse(allowed(OWNER));
    assertEquals(GateState.UNLINKED, gate(OWNER));
    assertTrue(streams.status(OWNER, "Owner").streamLinkOptional().isEmpty());
    assertThrows(
        IllegalStateException.class,
        () -> streams.link(OWNER, "Owner", StreamProviderId.TWITCH, "other"));
    assertTrue(feed(StreamMetadataProvider.none()).snapshot(audience).streamers().isEmpty());
    populate(ledger);
    assertEquals(GateState.NOT_LIVE, gate(OWNER));
    assertEquals(GateState.NOT_LIVE, gate(GUEST));
    assertFalse(allowed(OWNER));
    mode(false);
    assertTrue(allowed(OWNER));
    assertEquals("123", streams.status(OWNER, "Owner").streamLink().channel());
    assertEquals(GateState.UNLINKED, gate(GUEST));
  }

  @Test
  void bypassAndManualAccessStillWorkWithoutOwnership() {
    assertTrue(guard.decide(OWNER, "Owner", GuardedAction.BLOCK_BREAK, true).allowed());
    new BypassService(players, clock).grant(OWNER, "Owner", null, null, "event");
    assertEquals(GateState.BYPASSED, gate(OWNER));
    assertTrue(allowed(OWNER));
    streams.manuallyVerify(GUEST, "Guest", "event");
    assertTrue(allowed(GUEST));
    assertEquals(GateState.VERIFIED, gate(GUEST));
    streams.unverify(GUEST, "Guest", "done");
    assertFalse(allowed(GUEST));
  }

  private static final List<StreamVerificationTarget> BOTH =
      List.of(
          new StreamVerificationTarget(OWNER, "Owner"),
          new StreamVerificationTarget(GUEST, "Guest"));

  @Test
  void verifiesEveryEligibleAccountOnceInOneRoundAndAcceptsEitherLiveProvider() {
    populate(ledger);
    var rounds = new AtomicInteger();
    provider =
        new StreamVerificationProvider() {
          @Override
          public VerificationResult verify(StreamLink link) {
            throw new AssertionError("Expected batch");
          }

          @Override
          public Map<StreamLink, VerificationResult> verifyAll(Collection<StreamLink> links) {
            rounds.incrementAndGet();
            assertEquals(2, links.size());
            assertEquals(Set.of(TWITCH.streamLink(), YOUTUBE.streamLink()), Set.copyOf(links));
            return Map.of(
                TWITCH.streamLink(),
                VerificationResult.unavailable(StreamProviderId.TWITCH, "down"),
                YOUTUBE.streamLink(),
                VerificationResult.live(StreamProviderId.YOUTUBE, "live"));
          }
        };
    mode(true);
    var results = streams.verifyAll(BOTH);
    assertEquals(1, rounds.get());
    assertTrue(results.get(OWNER).live());
    assertFalse(results.get(GUEST).live());
    assertTrue(allowed(OWNER));
    assertFalse(allowed(GUEST));
    assertEquals(YOUTUBE.streamLink(), streams.status(OWNER, "Owner").streamLink());
    assertEquals(
        "UCexample",
        feed(StreamMetadataProvider.none())
            .snapshot(List.of(new LiveFeedPlayer(OWNER, "Owner")))
            .streamers()
            .get(0)
            .channel());
  }

  @Test
  void partialOutageKeepsPreviousStatusAndOfflineNeverRevokes() {
    populate(ledger);
    var live = streams.verify(OWNER, "Owner");
    assertTrue(live.live());
    open(NOW.plusSeconds(10));
    provider =
        link ->
            link.equals(TWITCH.streamLink())
                ? VerificationResult.offline(link.providerId(), "offline")
                : VerificationResult.unavailable(link.providerId(), "down");
    mode(true);
    assertEquals(live, streams.verify(OWNER, "Owner"));
    assertEquals(live, streams.status(OWNER, "Owner").verificationStatus());
    provider = link -> VerificationResult.offline(link.providerId(), "offline");
    mode(true);
    assertFalse(streams.verify(OWNER, "Owner").live());
    assertEquals(GateState.NOT_LIVE, gate(OWNER));
    assertEquals(2, ledger.eligible(OWNER).size());
    assertEquals(1, ledger.eligible(GUEST).size());
  }

  @Test
  void logoutDuringProviderCheckDiscardsTheResult() {
    populate(ledger);
    provider =
        link -> {
          authenticated.remove(GUEST);
          return VerificationResult.live(link.providerId(), "late");
        };
    mode(true);
    assertFalse(streams.verify(GUEST, "Guest").live());
    authenticated.add(GUEST);
    assertEquals(GateState.NOT_LIVE, gate(GUEST));
  }

  @Test
  void grantRemovedAndReissuedDuringCheckCannotReceiveOldResult() {
    populate(ledger);
    provider =
        link -> {
          ledger.removeGrant(TWITCH, GUEST, null);
          ledger.grant(TWITCH, GUEST, null);
          return VerificationResult.live(link.providerId(), "stale");
        };
    mode(true);
    assertFalse(streams.verify(GUEST, "Guest").live());
    assertEquals(GateState.NOT_LIVE, gate(GUEST));
    assertFalse(allowed(GUEST));
  }

  @Test
  void staleBatchCannotRestoreAnInvalidatedAccount() {
    populate(ledger);
    sessions.playerJoined(GUEST);
    provider =
        link -> {
          if (link.equals(TWITCH.streamLink())) {
            ledger.invalidate(TWITCH);
            return VerificationResult.live(link.providerId(), "stale");
          }
          return VerificationResult.offline(link.providerId(), "offline");
        };
    mode(true);
    var statuses = streams.verifyAll(BOTH);
    assertFalse(statuses.get(GUEST).live());
    assertFalse(statuses.get(OWNER).live());
    assertFalse(allowed(GUEST));
    assertEquals(GateState.UNLINKED, gate(GUEST));
    assertEquals(GateState.NOT_LIVE, gate(OWNER));
  }

  @Test
  void eachPlayersAllowanceStartsWhenTheirLastFreshLiveLinkIsRevoked() throws IOException {
    populate(ledger);
    sessions.playerJoined(OWNER);
    sessions.playerJoined(GUEST);
    streams.verifyAll(BOTH);
    assertTrue(allowed(GUEST));
    ledger.unlink(OWNER, StreamProviderId.TWITCH);
    assertEquals(
        Map.of(GUEST, NOW.plusSeconds(120)),
        new JsonVerifiedAccountStore(directory).load().deadlines());
    assertEquals(GateState.VERIFIED, gate(OWNER));
    assertEquals(YOUTUBE.streamLink(), streams.status(OWNER, "Owner").streamLink());
    assertTrue(streams.status(GUEST, "Guest").streamLinkOptional().isEmpty());
    sessions.playerLeft(GUEST);
    sessions.playerJoined(GUEST);
    assertTrue(allowed(GUEST));
    assertEquals(GateState.BYPASSED, gate(GUEST));
    open(NOW.plusSeconds(60));
    sessions.playerJoined(OWNER);
    assertTrue(allowed(OWNER));
    ledger.invalidate(YOUTUBE);
    open(NOW.plusSeconds(120).minusNanos(1));
    for (var player : List.of(OWNER, GUEST)) {
      assertTrue(allowed(player));
      assertEquals(GateState.BYPASSED, gate(player));
    }
    open(NOW.plusSeconds(120));
    assertFalse(allowed(GUEST));
    assertEquals(GateState.UNLINKED, gate(GUEST));
    open(NOW.plusSeconds(180).minusNanos(1));
    assertTrue(allowed(OWNER));
    assertEquals(GateState.BYPASSED, gate(OWNER));
    open(NOW.plusSeconds(180));
    assertFalse(allowed(OWNER));
    assertEquals(GateState.UNLINKED, gate(OWNER));
  }

  @Test
  void aLaterLiveCheckClearsTheDeadlineAndAllowsAnotherFullTwoMinutes() throws IOException {
    var store = new JsonVerifiedAccountStore(directory);
    populate(ledger);
    sessions.playerJoined(GUEST);
    streams.verify(GUEST, "Guest");
    ledger.removeGrant(TWITCH, GUEST, OPERATOR);
    open(NOW.plusSeconds(600));
    assertFalse(allowed(GUEST));
    ledger.grant(TWITCH, GUEST, OPERATOR);
    assertEquals(NOW.plusSeconds(120), store.load().deadlines().get(GUEST));
    assertTrue(streams.verify(GUEST, "Guest").live());
    assertFalse(store.load().deadlines().containsKey(GUEST));

    open(NOW.plusSeconds(660));
    sessions.playerJoined(GUEST);
    ledger.invalidate(TWITCH);
    open(NOW.plusSeconds(780).minusNanos(1));
    assertTrue(allowed(GUEST));
    open(NOW.plusSeconds(780));
    assertFalse(allowed(GUEST));
  }

  @Test
  void offlineRelinkAndFurtherRevocationKeepTheFirstDeadline() {
    ledger.link(OWNER, TWITCH, "Alex");
    sessions.playerJoined(OWNER);
    streams.verify(OWNER, "Owner");
    ledger.invalidate(TWITCH);
    open(NOW.plusSeconds(60));
    sessions.playerJoined(OWNER);
    ledger.link(OWNER, TWITCH, "Alex");
    assertTrue(allowed(OWNER));
    provider = link -> VerificationResult.offline(link.providerId(), "offline");
    mode(true);
    assertFalse(streams.verify(OWNER, "Owner").live());
    assertTrue(allowed(OWNER));
    ledger.invalidate(TWITCH);
    open(NOW.plusSeconds(119));
    assertTrue(allowed(OWNER));
    open(NOW.plusSeconds(120));
    assertFalse(allowed(OWNER));
  }

  @Test
  void reconnectDuringOrAfterAllowanceCannotAddJoinGrace() {
    var grace =
        new StreamGuardPolicy(
            EnumSet.allOf(GuardedAction.class), Duration.ofMinutes(5), Duration.ofMinutes(30), AGE);
    populate(ledger);
    sessions.playerJoined(GUEST);
    streams.verify(GUEST, "Guest");
    ledger.removeGrant(TWITCH, GUEST, OPERATOR);
    sessions.playerLeft(GUEST);

    open(NOW.plusSeconds(60));
    sessions.playerJoined(GUEST);
    guard = new AccessService(access, sessions, grace, clock);
    assertTrue(allowed(GUEST));
    guard =
        new AccessService(
            access, sessions, grace, Clock.fixed(NOW.plusSeconds(120), ZoneOffset.UTC));
    assertFalse(allowed(GUEST));

    open(NOW.plusSeconds(121));
    sessions.playerJoined(GUEST);
    sessions.playerJoined(OWNER);
    guard = new AccessService(access, sessions, grace, clock);
    assertFalse(allowed(GUEST));
    assertTrue(allowed(OWNER));
    assertTrue(guard.decide(GUEST, "Guest", GuardedAction.BLOCK_BREAK, true).allowed());
    mode(false);
    guard = new AccessService(access, sessions, grace, clock);
    assertTrue(allowed(GUEST));
    mode(true);
    guard = new AccessService(access, sessions, grace, clock);
    streams.manuallyVerify(GUEST, "Guest", "event");
    assertTrue(allowed(GUEST));
  }

  @Test
  void onlyPlayingPlayersWithFreshChecksReceiveAllowance() {
    populate(ledger);
    streams.verifyAll(BOTH);
    sessions.playerJoined(GUEST);
    sessions.playerLeft(GUEST);
    authenticated.remove(GUEST);
    ledger.removeGrant(TWITCH, GUEST, OPERATOR);
    authenticated.add(GUEST);
    assertFalse(allowed(GUEST));
    assertTrue(allowed(OWNER));
    open(NOW.plus(AGE));
    sessions.playerJoined(OWNER);
    ledger.invalidate(TWITCH);
    ledger.invalidate(YOUTUBE);
    assertFalse(allowed(OWNER));
  }

  @Test
  void grantRemovalAllowsOnlyThePlayingGuestForTwoMinutes() {
    populate(ledger);
    sessions.playerJoined(GUEST);
    streams.verifyAll(BOTH);
    ledger.removeGrant(TWITCH, GUEST, OPERATOR);
    assertTrue(allowed(GUEST));
    assertTrue(ledger.eligible(GUEST).isEmpty());
    open(NOW.plusSeconds(120));
    assertFalse(allowed(GUEST));
    assertTrue(allowed(OWNER));
  }

  @Test
  void replacingALiveAccountCannotTransferItsCheck() {
    populate(ledger);
    sessions.playerJoined(OWNER);
    streams.verify(OWNER, "Owner");
    ledger.link(OWNER, new AccountId(StreamProviderId.TWITCH, "456"), "New");
    ledger.invalidate(YOUTUBE);
    assertTrue(allowed(OWNER));
    assertTrue(streams.status(OWNER, "Owner").verificationStatusOptional().isEmpty());
    open(NOW.plusSeconds(120));
    assertEquals(GateState.NOT_LIVE, gate(OWNER));
    assertFalse(allowed(OWNER));
  }

  @Test
  void feedRequiresReturnedLoginAndNeverPublishesStableTwitchId() {
    populate(ledger);
    streams.verify(GUEST, "Guest");
    var audience = List.of(new LiveFeedPlayer(GUEST, "Guest"));
    assertTrue(feed(StreamMetadataProvider.none()).snapshot(audience).streamers().isEmpty());
    var feed =
        feed(
            link -> {
              assertEquals(TWITCH.streamLink(), link);
              return Optional.of(new LiveStreamMetadata("renamed", null, null, null, null, null));
            });
    var streamer = feed.snapshot(audience).streamers().get(0);
    assertEquals("renamed", streamer.channel());
    assertEquals("renamed", streamer.embed().channel());
    assertEquals("https://twitch.tv/renamed", streamer.url());
    sessions.playerJoined(GUEST);
    ledger.invalidate(TWITCH);
    assertTrue(allowed(GUEST));
    assertTrue(feed.snapshot(audience).streamers().isEmpty());
  }

  @Test
  void manualStatusDoesNotAdvertiseAnUncheckedAccount() {
    populate(ledger);
    streams.manuallyVerify(OWNER, "Owner", "manual");
    assertTrue(allowed(OWNER));
    assertTrue(
        feed(link -> Optional.of(new LiveStreamMetadata("someone", null, null, null, null, null)))
            .snapshot(List.of(new LiveFeedPlayer(OWNER, "Owner")))
            .streamers()
            .isEmpty());
  }

  @Test
  void revocationWhileLoadingMetadataSuppressesTheFormerAccount() {
    populate(ledger);
    streams.verify(GUEST, "Guest");
    var feed =
        feed(
            link -> {
              ledger.removeGrant(TWITCH, GUEST, null);
              return Optional.of(new LiveStreamMetadata("renamed", null, null, null, null, null));
            });
    assertTrue(feed.snapshot(List.of(new LiveFeedPlayer(GUEST, "Guest"))).streamers().isEmpty());
  }

  @Test
  void aGrantAndAnOwnedAccountOnTheSameProviderHaveIndependentChecks() {
    populate(ledger);
    var second = new AccountId(StreamProviderId.TWITCH, "456");
    ledger.link(GUEST, second, "Guest");
    provider =
        link ->
            link.equals(TWITCH.streamLink())
                ? VerificationResult.live(link.providerId(), "live")
                : VerificationResult.offline(link.providerId(), "offline");
    mode(true);
    assertTrue(streams.verify(GUEST, "Guest").live());
    assertEquals(TWITCH.streamLink(), streams.status(GUEST, "Guest").streamLink());
    authenticated.remove(GUEST);
    ledger.removeGrant(TWITCH, GUEST, null);
    authenticated.add(GUEST);
    assertEquals(second.streamLink(), streams.status(GUEST, "Guest").streamLink());
    assertEquals(GateState.NOT_LIVE, gate(GUEST));
    assertFalse(allowed(GUEST));
  }

  @Test
  void replacementUsesConfiguredFreshnessForEachPlayingPlayer() {
    populate(ledger);
    ledger.grant(TWITCH, OPERATOR, null);
    streams.verifyAll(BOTH);
    open(NOW.plus(AGE).minusSeconds(1));
    sessions.playerJoined(GUEST);
    sessions.playerJoined(OPERATOR);
    ledger.link(OWNER, new AccountId(StreamProviderId.TWITCH, "456"), "New");
    assertTrue(allowed(GUEST));
    assertFalse(allowed(OPERATOR));
    open(NOW.plus(AGE).plusSeconds(119));
    assertFalse(allowed(GUEST));
  }

  @Test
  void manualVerificationSurvivesRechecksAndUnverifyClearsPreviousLiveChecks() {
    populate(ledger);
    streams.verify(GUEST, "Guest");
    streams.manuallyVerify(GUEST, "Guest", "event");
    provider = link -> VerificationResult.offline(link.providerId(), "offline");
    mode(true);
    streams.verify(GUEST, "Guest");
    assertTrue(allowed(GUEST));
    provider = link -> VerificationResult.live(link.providerId(), "live");
    mode(true);
    streams.verify(GUEST, "Guest");
    streams.unverify(GUEST, "Guest", "done");
    assertFalse(allowed(GUEST));
  }

  @Test
  void manualAccessDoesNotHideAConfirmedLiveStream() {
    ledger.link(OWNER, YOUTUBE, "Alex");
    streams.manuallyVerify(OWNER, "Owner", "event");
    streams.verify(OWNER, "Owner");
    var audience = List.of(new LiveFeedPlayer(OWNER, "Owner"));
    assertEquals(1, feed(StreamMetadataProvider.none()).snapshot(audience).streamers().size());
    open(NOW.plus(AGE));
    assertTrue(allowed(OWNER));
    assertTrue(feed(StreamMetadataProvider.none()).snapshot(audience).streamers().isEmpty());
  }

  @Test
  void lateLiveCheckCannotOverwriteAReopenedLedger() {
    populate(ledger);
    provider =
        link -> {
          ledger.close();
          open(NOW);
          ledger.unlink(OWNER, StreamProviderId.TWITCH);
          return VerificationResult.live(link.providerId(), "late");
        };
    mode(true);
    streams.verify(GUEST, "Guest");
    open(NOW);
    assertTrue(ledger.account(TWITCH).isEmpty());
  }
}
