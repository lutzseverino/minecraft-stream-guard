package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class OAuthLinking {
  private static final int LIFETIME_SECONDS = 600;
  private static final int MAX_PROOFS = 8;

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

  public record Result(
      String locale,
      Outcome outcome,
      StreamProviderId provider,
      String account,
      String playerName) {
    @Override
    public String toString() {
      return "OAuth result [" + outcome + "]";
    }
  }

  public record Confirmation(
      String locale, String playerName, String proof, String browserKey, int seconds) {
    @Override
    public String toString() {
      return "OAuth confirmation [redacted]";
    }
  }

  public record Start(String authorization, String browserKey, int seconds) {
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
  // All indexes share this service's monitor. Only current retains an in-flight exchange.
  private final Map<PlayerProvider, Attempt> current = new HashMap<>();
  private final Map<String, Attempt> pending = new HashMap<>();
  private final Map<String, Attempt> forms = new HashMap<>();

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
      invalidate(player);
      return Optional.empty();
    }
    Instant now = clock.instant();
    current
        .values()
        .removeIf(
            attempt -> {
              boolean previousLogin =
                  player.equals(attempt.player) && !session.get().equals(attempt.session);
              if (!previousLogin && now.isBefore(attempt.deadline)) {
                return false;
              }
              discard(attempt);
              return true;
            });
    Attempt attempt =
        new Attempt(
            player,
            name,
            provider,
            locale,
            session.get(),
            now.plusSeconds(LIFETIME_SECONDS),
            randomKey(16));
    PlayerProvider key = attempt.playerProvider();
    invalidate(key);
    current.put(key, attempt);
    pending.put(attempt.key, attempt);
    return Optional.of(attempt.key);
  }

  public synchronized void shutdown() {
    stopped = true;
    current.clear();
    pending.clear();
    forms.clear();
  }

  public synchronized void invalidate(UUID player) {
    for (StreamProviderId provider : providers.keySet()) {
      invalidate(new PlayerProvider(player, provider));
    }
  }

  private void invalidate(PlayerProvider key) {
    Attempt removed = current.remove(key);
    if (removed != null) {
      discard(removed);
    }
  }

  public String defaultLocale() {
    return defaultLocale;
  }

  private void discard(Attempt attempt) {
    pending.remove(attempt.key);
    attempt.proofs.keySet().forEach(forms::remove);
    attempt.proofs.clear();
  }

  public synchronized Optional<Confirmation> start(StreamProviderId provider, String token) {
    Attempt attempt = pending.get(token);
    if (attempt == null
        || attempt.verifier != null
        || !provider.equals(attempt.provider)
        || !live(attempt)) {
      return Optional.empty();
    }
    if (attempt.proofs.size() == MAX_PROOFS) {
      String oldest = attempt.proofs.keySet().iterator().next();
      attempt.proofs.remove(oldest);
      forms.remove(oldest);
    }
    String proof = randomKey(16);
    String secret = randomKey(16);
    attempt.proofs.put(proof, secret);
    forms.put(proof, attempt);
    return Optional.of(
        new Confirmation(
            attempt.locale, attempt.name, proof, secret, attempt.remaining(clock.instant())));
  }

  public synchronized Optional<Start> confirm(
      StreamProviderId provider, String proof, String browserKey) {
    Attempt attempt = forms.get(proof);
    if (attempt == null
        || attempt.verifier != null
        || !provider.equals(attempt.provider)
        || browserKey == null
        || !MessageDigest.isEqual(bytes(attempt.proofs.get(proof)), bytes(browserKey))
        || !live(attempt)) {
      return Optional.empty();
    }
    // Claim every open form before issuing the independent callback credentials.
    discard(attempt);
    attempt.key = randomKey(16);
    attempt.browserKey = randomKey(16);
    attempt.verifier = randomKey(32);
    pending.put(attempt.key, attempt);
    String authorization =
        providers.get(provider).authorize(attempt.key, challenge(attempt.verifier));
    return Optional.of(
        new Start(authorization, attempt.browserKey, attempt.remaining(clock.instant())));
  }

  public Result callback(
      StreamProviderId provider, String state, String browserKey, String code, String error) {
    Attempt attempt;
    String verifier;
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
          || !live(attempt)
          || ((error == null || error.isBlank()) && (code == null || code.isBlank()))) {
        complete(attempt, attempt.result(Outcome.INVALID));
        return unknown(provider);
      }
      if (error != null) {
        Outcome outcome =
            "access_denied".equals(error) ? Outcome.CANCELLED : Outcome.PROVIDER_FAILURE;
        return complete(attempt, attempt.result(outcome));
      }
      verifier = attempt.verifier;
      attempt.verifier = null;
      attempt.browserKey = null;
      attempt.key = null;
    }
    Result result;
    try (OAuthProvider.Grant grant = providers.get(provider).exchange(code, verifier)) {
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
      return new Result(
          attempt.locale, outcome, attempt.provider, account.displayName(), attempt.name);
    } catch (Exception failure) {
      return attempt.result(Outcome.FAILED);
    }
  }

  private boolean live(Attempt attempt) {
    PlayerProvider key = attempt.playerProvider();
    if (current.get(key) != attempt) {
      return false;
    }
    if (sessions.current(attempt.player).filter(attempt.session::equals).isEmpty()) {
      invalidate(attempt.player);
      return false;
    }
    if (!clock.instant().isBefore(attempt.deadline)) {
      invalidate(key);
      return false;
    }
    return true;
  }

  private Result unknown(StreamProviderId provider) {
    return new Result(defaultLocale, Outcome.INVALID, provider, "", null);
  }

  private synchronized Result complete(Attempt attempt, Result result) {
    current.remove(attempt.playerProvider(), attempt);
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

  private record PlayerProvider(UUID player, StreamProviderId provider) {}

  private static final class Attempt {
    final UUID player;
    final String name;
    final StreamProviderId provider;
    final String locale;
    final String session;
    final Map<String, String> proofs = new LinkedHashMap<>();
    Instant deadline;
    String key;
    String browserKey;
    String verifier;

    PlayerProvider playerProvider() {
      return new PlayerProvider(player, provider);
    }

    int remaining(Instant now) {
      // A backward clock adjustment must never grant more than ten minutes at either step.
      Instant limit = now.plusSeconds(LIFETIME_SECONDS);
      if (limit.isBefore(deadline)) {
        deadline = limit;
      }
      return (int) Math.max(0, Duration.between(now, deadline).toSeconds());
    }

    Result result(Outcome outcome) {
      return new Result(locale, outcome, provider, "", name);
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
