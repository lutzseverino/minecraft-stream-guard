package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.application.VerifiedAccountStore.Check;
import com.lutzseverino.streamguard.application.VerifiedAccountStore.Snapshot;
import com.lutzseverino.streamguard.domain.AccountGrant;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.StreamLink;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.domain.VerificationStatus;
import com.lutzseverino.streamguard.domain.VerifiedAccount;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

public final class VerifiedAccountLedger {
  private static final Duration REVOCATION_ALLOWANCE = Duration.ofMinutes(2);

  public enum Result {
    SUCCESS,
    TAKEN,
    NOT_FOUND,
    STORAGE_FAILURE
  }

  private final VerifiedAccountStore store;
  private final Clock clock;
  private final Predicate<UUID> authenticated;
  private final Duration maximumStatusAge;
  private State state;
  private boolean readable;

  public VerifiedAccountLedger(
      VerifiedAccountStore store,
      Predicate<UUID> authenticated,
      Clock clock,
      Duration maximumStatusAge) {
    this.store = store;
    this.authenticated = authenticated;
    this.clock = clock;
    this.maximumStatusAge = maximumStatusAge;
    try {
      state = new State(store.load());
    } catch (IOException | IllegalArgumentException e) {
      state = new State(Snapshot.empty());
      readable = false;
      return;
    }
    readable = true;
  }

  /** Prevent late asynchronous checks from writing after the data directory is reopened. */
  public synchronized void close() {
    readable = false;
  }

  public synchronized Optional<VerifiedAccount> account(AccountId id) {
    return Optional.ofNullable(state.accounts.get(id));
  }

  public synchronized List<VerifiedAccount> eligible(UUID player) {
    return state.links(player).keySet().stream().map(state.accounts::get).toList();
  }

  public synchronized List<AccountGrant> grants(AccountId id) {
    return state.players.values().stream()
        .map(links -> links.get(id))
        .filter(entry -> entry != null && entry.grant() != null)
        .map(Entry::grant)
        .toList();
  }

  public synchronized Result link(UUID player, AccountId id, String displayName) {
    if (!readable) {
      return Result.STORAGE_FAILURE;
    }
    if (account(id).filter(a -> !a.owner().equals(player)).isPresent()) {
      return Result.TAKEN;
    }
    State next = new State(state);
    Instant now = clock.instant();
    state
        .owned(player, id.providerId())
        .filter(previous -> !previous.equals(id))
        .ifPresent(previous -> revoke(next, previous, now));
    next.accounts.put(id, new VerifiedAccount(id, displayName, player, now));
    if (!state.accounts.containsKey(id)) {
      next.add(player, id, null);
    }
    return commit(next);
  }

  public synchronized Result grant(AccountId id, UUID player, UUID operator) {
    if (!readable) {
      return Result.STORAGE_FAILURE;
    }
    if (!state.accounts.containsKey(id)) {
      return Result.NOT_FOUND;
    }
    if (state.links(player).containsKey(id)) {
      return Result.SUCCESS;
    }
    State next = new State(state);
    next.add(player, id, new AccountGrant(id, player, operator, clock.instant()));
    return commit(next);
  }

  public synchronized Result removeGrant(AccountId id, UUID player, UUID operator) {
    if (!readable) {
      return Result.STORAGE_FAILURE;
    }
    Entry entry = state.links(player).get(id);
    if (entry == null || entry.grant() == null) {
      return Result.NOT_FOUND;
    }
    State next = new State(state);
    remove(next, id, player, clock.instant());
    return commit(next);
  }

  public synchronized Result unlink(UUID player, StreamProviderId provider) {
    if (!readable) {
      return Result.STORAGE_FAILURE;
    }
    return state.owned(player, provider).map(this::invalidate).orElse(Result.NOT_FOUND);
  }

  public synchronized Result invalidate(AccountId id) {
    if (!readable) {
      return Result.STORAGE_FAILURE;
    }
    if (!state.accounts.containsKey(id)) {
      return Result.NOT_FOUND;
    }
    State next = new State(state);
    revoke(next, id, clock.instant());
    return commit(next);
  }

  private void revoke(State next, AccountId id, Instant now) {
    next.accounts.remove(id);
    for (UUID player : state.players.keySet()) {
      if (state.links(player).containsKey(id)) {
        remove(next, id, player, now);
      }
    }
  }

  private void remove(State next, AccountId id, UUID player, Instant now) {
    var remaining = next.links(player);
    Entry removed = remaining.remove(id);
    if (remaining.isEmpty()) {
      next.players.remove(player);
    }
    if (authenticated.test(player)
        && freshLive(removed.status(), now)
        && remaining.values().stream().noneMatch(entry -> freshLive(entry.status(), now))) {
      next.deadlines.putIfAbsent(player, now.plus(REVOCATION_ALLOWANCE));
    }
  }

  synchronized void recordChecks(
      Map<UUID, Eligibility> expected, Map<StreamLink, VerificationResult> results) {
    if (!readable) {
      return;
    }
    State next = new State(state);
    Instant now = clock.instant();
    boolean changed = false;
    for (var target : expected.entrySet()) {
      UUID player = target.getKey();
      if (!authenticated.test(player)) {
        continue;
      }
      Map<AccountId, VerificationResult> available = new LinkedHashMap<>();
      boolean unavailable = false;
      for (var link : target.getValue().links().entrySet()) {
        AccountId id = link.getKey();
        // Identity also rejects a removal and re-grant of the same ID while a check was running.
        if (state.links(player).get(id) != link.getValue()) {
          continue;
        }
        var result = results.get(id.streamLink());
        if (result == null || !result.available()) {
          unavailable = true;
        } else {
          available.put(id, result);
        }
      }
      boolean live = available.values().stream().anyMatch(VerificationResult::live);
      if (unavailable && !live) {
        continue;
      }
      if (live) {
        next.deadlines.remove(player);
      }
      for (var check : available.entrySet()) {
        var grant = state.links(player).get(check.getKey()).grant();
        next.links(player).put(check.getKey(), new Entry(grant, check.getValue().statusAt(now)));
        changed = true;
      }
    }
    if (changed) {
      saveChecks(next);
    }
  }

  synchronized void clearChecks(UUID player) {
    if (!readable || state.links(player).isEmpty()) {
      return;
    }
    State next = new State(state);
    next.links(player).replaceAll((id, entry) -> new Entry(entry.grant(), null));
    saveChecks(next);
  }

  private void saveChecks(State next) {
    try {
      save(next);
    } catch (IOException failure) {
      throw new UncheckedIOException("Could not save verified account checks", failure);
    }
  }

  private void save(State next) throws IOException {
    store.save(next.snapshot());
    state = next;
  }

  private Result commit(State next) {
    try {
      save(next);
      return Result.SUCCESS;
    } catch (IOException e) {
      return Result.STORAGE_FAILURE;
    }
  }

  boolean freshLive(VerificationStatus status) {
    return freshLive(status, clock.instant());
  }

  private boolean freshLive(VerificationStatus status, Instant now) {
    return status != null && status.grantsAccessAt(now, maximumStatusAge);
  }

  Optional<Eligibility> eligibility(UUID player) {
    return authenticated.test(player) ? Optional.of(storedEligibility(player)) : Optional.empty();
  }

  synchronized Eligibility storedEligibility(UUID player) {
    return new Eligibility(
        Collections.unmodifiableMap(state.links(player)), state.deadlines.get(player));
  }

  record Eligibility(Map<AccountId, Entry> links, Instant deadline) {}

  record Entry(AccountGrant grant, VerificationStatus status) {}

  // Each mutation edits a private copy. Published entries remain immutable during provider calls.
  private static final class State {
    final Map<AccountId, VerifiedAccount> accounts = new LinkedHashMap<>();
    final Map<UUID, Map<AccountId, Entry>> players = new LinkedHashMap<>();
    final Map<UUID, Instant> deadlines = new LinkedHashMap<>();

    State(State current) {
      accounts.putAll(current.accounts);
      current.players.forEach((player, links) -> players.put(player, new LinkedHashMap<>(links)));
      deadlines.putAll(current.deadlines);
    }

    State(Snapshot snapshot) {
      for (VerifiedAccount account : snapshot.accounts()) {
        if (owned(account.owner(), account.id().providerId()).isPresent()
            || accounts.putIfAbsent(account.id(), account) != null) {
          throw new IllegalArgumentException("Duplicate ownership");
        }
        add(account.owner(), account.id(), null);
      }
      for (AccountGrant grant : snapshot.grants()) {
        add(grant.player(), grant.account(), grant);
      }
      for (Check check : snapshot.checks()) {
        var links = links(check.player());
        Entry entry = links.get(check.account());
        if (entry == null || entry.status() != null) {
          throw new IllegalArgumentException("Unexpected account check");
        }
        links.put(check.account(), new Entry(entry.grant(), check.status()));
      }
      deadlines.putAll(snapshot.deadlines());
    }

    void add(UUID player, AccountId id, AccountGrant grant) {
      var links = players.computeIfAbsent(player, ignored -> new LinkedHashMap<>());
      if (!accounts.containsKey(id) || links.putIfAbsent(id, new Entry(grant, null)) != null) {
        throw new IllegalArgumentException("Unknown or duplicate account");
      }
    }

    Map<AccountId, Entry> links(UUID player) {
      return players.getOrDefault(player, Map.of());
    }

    Optional<AccountId> owned(UUID player, StreamProviderId provider) {
      return links(player).keySet().stream()
          .filter(id -> id.providerId().equals(provider) && accounts.get(id).owner().equals(player))
          .findFirst();
    }

    Snapshot snapshot() {
      List<AccountGrant> grants = new ArrayList<>();
      List<Check> checks = new ArrayList<>();
      players.forEach(
          (player, links) ->
              links.forEach(
                  (id, entry) -> {
                    if (entry.grant() != null) {
                      grants.add(entry.grant());
                    }
                    if (entry.status() != null) {
                      checks.add(new Check(player, id, entry.status()));
                    }
                  }));
      return new Snapshot(List.copyOf(accounts.values()), grants, checks, deadlines);
    }
  }
}
