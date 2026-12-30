package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class OAuthLinking {
  public static final int LIFETIME_SECONDS = 600;

  public interface Sessions {
    /** A fresh opaque identity for every login, absent once authentication expires. */
    Optional<String> current(UUID player);
  }

  public interface Links {
    Commit commit(
        UUID player, String name, StreamProviderId provider, String accountId, String displayName)
        throws Exception;
  }

  public interface Listener {
    void completed(UUID player, Result result);
  }

  public interface Text {
    String render(String locale, Outcome outcome, Map<String, String> placeholders);
  }

  public enum Commit {
    LINKED,
    TAKEN,
    FAILED
  }

  public enum Outcome {
    LINKED,
    TAKEN,
    INVALID,
    CANCELLED,
    NO_CHANNEL,
    PROVIDER_FAILURE,
    FAILED
  }

  public record Result(String locale, Outcome outcome, StreamProviderId provider, String account) {}

  public record Start(String authorization, String browserKey, Result failure) {
    @Override
    public String toString() {
      return "OAuth start [redacted]";
    }
  }

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private final SecureRandom random = new SecureRandom();
  private boolean stopped;
  private final Clock clock;
  private final Sessions sessions;
  private final Links links;
  private final Listener listener;
  private final Map<StreamProviderId, OAuthProvider> providers;
  private final String defaultLocale;
  // Both indexes share this service's monitor. Only current retains an in-flight exchange.
  private final Map<UUID, Attempt> current = new HashMap<>();
  private final Map<String, Attempt> pending = new HashMap<>();

  public OAuthLinking(
      Clock clock,
      Sessions sessions,
      Links links,
      Listener listener,
      Map<StreamProviderId, OAuthProvider> providers,
      String defaultLocale) {
    this.clock = clock;
    this.sessions = sessions;
    this.links = links;
    this.listener = listener;
    this.providers = Map.copyOf(providers);
    this.defaultLocale = defaultLocale;
  }

  public synchronized Optional<String> create(
      UUID player, String name, StreamProviderId provider, String locale) {
    if (stopped || !providers.containsKey(provider)) {
      return Optional.empty();
    }
    Optional<String> session = sessions.current(player);
    if (session.isEmpty()) {
      return Optional.empty();
    }
    Instant now = clock.instant();
    current
        .values()
        .removeIf(
            attempt -> {
              if (now.isBefore(attempt.deadline)) {
                return false;
              }
              pending.remove(attempt.key);
              return true;
            });
    invalidate(player);
    Attempt attempt =
        new Attempt(
            player,
            name,
            provider,
            locale,
            session.get(),
            now.plusSeconds(LIFETIME_SECONDS),
            randomKey(16));
    current.put(player, attempt);
    pending.put(attempt.key, attempt);
    return Optional.of(attempt.key);
  }

  public synchronized void shutdown() {
    stopped = true;
    current.clear();
    pending.clear();
  }

  public synchronized void invalidate(UUID player) {
    Attempt removed = current.remove(player);
    if (removed != null) {
      pending.remove(removed.key);
    }
  }

  public synchronized Start start(StreamProviderId provider, String token) {
    Attempt attempt = pending.get(token);
    if (attempt == null || attempt.verifier != null) {
      return new Start(null, null, unknown(provider));
    }
    if (!provider.equals(attempt.provider) || !live(attempt)) {
      return new Start(null, null, complete(attempt, attempt.result(Outcome.INVALID)));
    }
    pending.remove(token);
    attempt.key = randomKey(16);
    // A copy of the state in the authorization URL cannot stand in for the browser secret.
    attempt.browserKey = randomKey(16);
    attempt.verifier = randomKey(32);
    // Honor both deadlines, including when the wall clock moved backwards before redemption.
    Instant stateDeadline = clock.instant().plusSeconds(LIFETIME_SECONDS);
    if (stateDeadline.isBefore(attempt.deadline)) {
      attempt.deadline = stateDeadline;
    }
    pending.put(attempt.key, attempt);
    String authorization =
        providers.get(provider).authorize(attempt.key, challenge(attempt.verifier));
    return new Start(authorization, attempt.browserKey, null);
  }

  public Result callback(
      StreamProviderId provider, String state, String browserKey, String code, String error) {
    Attempt attempt;
    synchronized (this) {
      attempt = pending.get(state);
      if (attempt == null || attempt.verifier == null) {
        return unknown(provider);
      }
      // Burn recognized state even on a browser or provider mismatch. A retry needs a new attempt.
      pending.remove(state);
      if (!provider.equals(attempt.provider)
          || browserKey == null
          || !MessageDigest.isEqual(bytes(attempt.browserKey), bytes(browserKey))
          || !live(attempt)) {
        return complete(attempt, attempt.result(Outcome.INVALID));
      }
      if (error != null) {
        Outcome outcome =
            "access_denied".equals(error) ? Outcome.CANCELLED : Outcome.PROVIDER_FAILURE;
        return complete(attempt, attempt.result(outcome));
      }
      if (code == null || code.isBlank()) {
        return complete(attempt, attempt.result(Outcome.INVALID));
      }
    }
    Result result;
    try (OAuthProvider.Grant grant = providers.get(provider).exchange(code, attempt.verifier)) {
      result = commit(attempt, grant.account());
    } catch (RuntimeException failure) {
      result = attempt.result(Outcome.PROVIDER_FAILURE);
    }
    return complete(attempt, result);
  }

  private synchronized Result commit(Attempt attempt, Optional<OAuthProvider.Account> identity) {
    if (!live(attempt)) {
      return attempt.result(Outcome.INVALID);
    }
    if (identity.isEmpty()) {
      return attempt.result(Outcome.NO_CHANNEL);
    }
    OAuthProvider.Account account = identity.get();
    try {
      Commit saved =
          links.commit(
              attempt.player, attempt.name, attempt.provider, account.id(), account.displayName());
      Outcome outcome =
          switch (saved) {
            case LINKED -> Outcome.LINKED;
            case TAKEN -> Outcome.TAKEN;
            case FAILED -> Outcome.FAILED;
          };
      return new Result(attempt.locale, outcome, attempt.provider, account.displayName());
    } catch (Exception failure) {
      return attempt.result(Outcome.FAILED);
    }
  }

  private boolean live(Attempt attempt) {
    return current.get(attempt.player) == attempt
        && sessions.current(attempt.player).filter(attempt.session::equals).isPresent()
        && clock.instant().isBefore(attempt.deadline);
  }

  private Result unknown(StreamProviderId provider) {
    return new Result(defaultLocale, Outcome.INVALID, provider, "");
  }

  private synchronized Result complete(Attempt attempt, Result result) {
    current.remove(attempt.player, attempt);
    pending.remove(attempt.key);
    if (!stopped) {
      listener.completed(attempt.player, result);
    }
    return result;
  }

  private String randomKey(int length) {
    byte[] key = new byte[length];
    random.nextBytes(key);
    return ENCODER.encodeToString(key);
  }

  private static byte[] bytes(String value) {
    return value.getBytes(StandardCharsets.UTF_8);
  }

  private static String challenge(String verifier) {
    try {
      return ENCODER.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes(verifier)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 unavailable");
    }
  }

  private static final class Attempt {
    final UUID player;
    final String name;
    final StreamProviderId provider;
    final String locale;
    final String session;
    Instant deadline;
    String key;
    String browserKey;
    String verifier;

    Result result(Outcome outcome) {
      return new Result(locale, outcome, provider, "");
    }

    Attempt(
        UUID player,
        String name,
        StreamProviderId provider,
        String locale,
        String session,
        Instant deadline,
        String key) {
      this.player = player;
      this.name = name;
      this.provider = provider;
      this.locale = locale;
      this.session = session;
      this.deadline = deadline;
      this.key = key;
    }
  }
}
