package com.lutzseverino.streamguard.application;

import static com.lutzseverino.streamguard.domain.StreamProviderId.TWITCH;
import static com.lutzseverino.streamguard.domain.StreamProviderId.YOUTUBE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.application.OAuthLinking.Commit;
import com.lutzseverino.streamguard.application.OAuthLinking.Outcome;
import com.lutzseverino.streamguard.application.OAuthLinking.Result;
import com.lutzseverino.streamguard.application.OAuthLinking.Start;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class OAuthLinkingTest {
  private final UUID player = UUID.randomUUID();
  private final Map<UUID, String> sessions = new HashMap<>(Map.of(player, "first"));
  private final List<UUID> commits = new ArrayList<>();
  private final List<Outcome> outcomes = new ArrayList<>();
  private Runnable duringLookup = () -> {};
  private int revoked;
  private Instant now = Instant.EPOCH;
  private final Clock clock =
      new Clock() {
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
          return Clock.fixed(now, zone);
        }

        public Instant instant() {
          return now;
        }
      };
  private final OAuthProvider provider =
      new OAuthProvider() {
        public String authorize(String state, String challenge) {
          return state;
        }

        public Grant exchange(String code, String verifier) {
          return new Grant() {
            public Optional<Account> account() {
              duringLookup.run();
              return Optional.of(new Account("stable", "channel"));
            }

            public void close() {
              revoked++;
            }
          };
        }
      };

  private OAuthLinking service() {
    return new OAuthLinking(
        clock,
        id -> Optional.ofNullable(sessions.get(id)),
        (id, name, providerId, account, display) -> {
          commits.add(id);
          return Commit.LINKED;
        },
        (id, result) -> {
          assertEquals(player, id);
          outcomes.add(result.outcome());
        },
        Map.of(TWITCH, provider, YOUTUBE, provider),
        "default");
  }

  private final OAuthLinking linking = service();

  private String create(StreamProviderId id) {
    return linking.create(player, "player", id, "es_ES").orElseThrow();
  }

  private Start confirm(String token) {
    var page = linking.start(TWITCH, token).orElseThrow();
    assertFalse(page.toString().contains(page.proof()));
    assertFalse(page.toString().contains(page.browserKey()));
    return linking.confirm(TWITCH, page.proof(), page.browserKey()).orElseThrow();
  }

  private Result finish(Start start) {
    return linking.callback(TWITCH, start.authorization(), start.browserKey(), "code", null);
  }

  @Test
  void onlyCurrentUuidSessionCanStartAndFinishOnce() {
    assertTrue(linking.create(UUID.randomUUID(), "player", TWITCH, "en_US").isEmpty());
    assertTrue(linking.create(player, "player", StreamProviderId.MANUAL, "en_US").isEmpty());
    String attempt = create(TWITCH);
    assertTrue(attempt.matches("[a-zA-Z0-9_-]{22}"));
    assertTrue(service().start(TWITCH, attempt).isEmpty());
    Start start = confirm(attempt);
    assertTrue(start.authorization().matches("[a-zA-Z0-9_-]{22}"));
    assertFalse(start.toString().contains(start.browserKey()));
    assertFalse(start.toString().contains(start.authorization()));
    assertTrue(linking.start(TWITCH, attempt).isEmpty());
    assertEquals(Outcome.LINKED, finish(start).outcome());
    assertEquals(Outcome.INVALID, finish(start).outcome());
    assertEquals(List.of(player), commits);
    assertEquals(List.of(Outcome.LINKED), outcomes);
  }

  @Test
  void deadlineIsExclusiveAndStartCannotExtendIt() {
    String attempt = create(TWITCH);
    now = now.plusSeconds(600);
    assertTrue(linking.start(TWITCH, attempt).isEmpty());
    attempt = create(TWITCH);
    now = now.plusSeconds(599);
    Start start = confirm(attempt);
    now = now.plusSeconds(1);
    Result stale = finish(start);
    assertEquals("default", stale.locale());
    assertEquals(Outcome.INVALID, stale.outcome());
    assertTrue(commits.isEmpty());
    attempt = create(TWITCH);
    now = now.plusSeconds(600).minusNanos(1);
    assertEquals(Outcome.LINKED, finish(confirm(attempt)).outcome());
  }

  @Test
  void sessionAndReplacementAreCheckedBeforeBothRedemptions() {
    for (Runnable invalidate :
        List.<Runnable>of(
            () -> sessions.remove(player),
            () -> sessions.put(player, "next"),
            () -> linking.invalidate(player),
            () -> create(TWITCH))) {
      sessions.put(player, "first");
      String token = create(TWITCH);
      invalidate.run();
      assertTrue(linking.start(TWITCH, token).isEmpty());
      sessions.put(player, "first");
      Start start = confirm(create(TWITCH));
      invalidate.run();
      assertEquals(Outcome.INVALID, finish(start).outcome());
    }
    assertTrue(commits.isEmpty());
  }

  @Test
  void replacingYouTubeLeavesTwitchUsableBeforeAndAfterConfirmation() {
    String twitch = create(TWITCH);
    String youtube = create(YOUTUBE);
    Start start = confirm(twitch);
    String replacement = create(YOUTUBE);
    assertTrue(linking.start(YOUTUBE, youtube).isEmpty());
    assertEquals(Outcome.LINKED, finish(start).outcome());
    assertTrue(linking.start(YOUTUBE, replacement).isPresent());
  }

  @Test
  void logoutOrSessionChangeEndsBothProviders() {
    for (Runnable invalidate :
        List.<Runnable>of(
            () -> sessions.remove(player),
            () -> sessions.put(player, "next"),
            () -> linking.invalidate(player))) {
      sessions.put(player, "first");
      Start twitch = confirm(create(TWITCH));
      String youtube = create(YOUTUBE);
      invalidate.run();
      assertTrue(linking.start(YOUTUBE, youtube).isEmpty());
      assertEquals(Outcome.INVALID, finish(twitch).outcome());
    }
    assertTrue(commits.isEmpty());
  }

  @Test
  void aStaleLinkCannotEndAnAttemptFromTheNextLogin() {
    String stale = create(YOUTUBE);
    sessions.put(player, "next");
    String fresh = create(TWITCH);
    assertTrue(linking.start(YOUTUBE, stale).isEmpty());
    assertEquals(Outcome.LINKED, finish(confirm(fresh)).outcome());
  }

  @Test
  void shutdownDuringExchangeRejectsLateCommitsAndNewAttempts() {
    duringLookup = linking::shutdown;
    assertEquals(Outcome.INVALID, finish(confirm(create(TWITCH))).outcome());
    assertTrue(commits.isEmpty());
    assertTrue(linking.create(player, "player", TWITCH, "es_ES").isEmpty());
    assertEquals(1, revoked);
  }

  @Test
  void expiryWhileProviderIsAnsweringCannotCommit() {
    duringLookup = () -> now = now.plusSeconds(600);
    assertEquals(Outcome.INVALID, finish(confirm(create(TWITCH))).outcome());
    assertTrue(commits.isEmpty());
    assertEquals(1, revoked);
    assertEquals(List.of(Outcome.INVALID), outcomes);
  }

  @Test
  void stateHasItsOwnDeadlineEvenWhenClockMovesBackBeforeStart() {
    String attempt = create(TWITCH);
    now = now.minusSeconds(1);
    Start start = confirm(attempt);
    now = now.plusSeconds(600);
    assertEquals(Outcome.INVALID, finish(start).outcome());
    assertTrue(commits.isEmpty());
  }
}
