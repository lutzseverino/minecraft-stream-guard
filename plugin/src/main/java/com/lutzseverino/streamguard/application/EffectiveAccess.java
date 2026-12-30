package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.PlayerAccessRecord;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.domain.VerificationStatus;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Projects the player's eligible links without changing their nomination in player data. */
public final class EffectiveAccess {
  private final PlayerAccessRepository repository;
  private final VerifiedAccountLedger ledger;

  public EffectiveAccess(
      PlayerAccessRepository repository, boolean ownershipMode, VerifiedAccountLedger ledger) {
    this.repository = repository;
    this.ledger = ownershipMode ? Objects.requireNonNull(ledger) : null;
  }

  PlayerAccessRepository repository() {
    return repository;
  }

  VerifiedAccountLedger ledger() {
    return ledger;
  }

  boolean ownershipMode() {
    return ledger != null;
  }

  View forPlayer(UUID player, String name) {
    if (!ownershipMode()) {
      return new View(repository.getOrCreate(player, name), null, true);
    }
    return ledger
        .eligibility(player)
        .map(
            eligibility ->
                new View(project(player, name, eligibility), eligibility.deadline(), true))
        .orElseGet(() -> new View(PlayerAccessRecord.empty(player, name), null, false));
  }

  PlayerAccessRecord storedRecord(UUID player, String name) {
    return ownershipMode()
        ? project(player, name, ledger.storedEligibility(player))
        : repository.getOrCreate(player, name);
  }

  private PlayerAccessRecord project(
      UUID player, String name, VerifiedAccountLedger.Eligibility eligibility) {
    PlayerAccessRecord stored = repository.getOrCreate(player, name);
    AccountId selected = null;
    VerificationStatus status = null;
    for (var link : eligibility.links().entrySet()) {
      var candidate = link.getValue().status();
      if (selected == null || better(candidate, status)) {
        selected = link.getKey();
        status = candidate;
      }
    }
    if (stored.verificationStatus() != null
        && StreamProviderId.MANUAL.equals(stored.verificationStatus().providerId())
        && !ledger.freshLive(status)) {
      status = stored.verificationStatus();
    }
    return stored
        .withStreamLink(selected == null ? null : selected.streamLink())
        .withVerificationStatus(status);
  }

  private static boolean better(VerificationStatus candidate, VerificationStatus current) {
    if (candidate == null) {
      return false;
    }
    if (current == null) {
      return true;
    }
    return candidate.live() != current.live()
        ? candidate.live()
        : candidate.checkedAt().isAfter(current.checkedAt());
  }

  record View(PlayerAccessRecord record, Instant deadline, boolean identityAllowed) {
    boolean allowanceAt(Instant now) {
      return deadline != null && now.isBefore(deadline);
    }
  }
}
