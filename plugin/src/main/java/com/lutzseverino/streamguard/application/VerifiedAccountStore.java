package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.domain.AccountGrant;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.VerificationStatus;
import com.lutzseverino.streamguard.domain.VerifiedAccount;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public interface VerifiedAccountStore {
  Snapshot load() throws IOException;

  void save(Snapshot snapshot) throws IOException;

  record Check(UUID player, AccountId account, VerificationStatus status) {
    public Check {
      Objects.requireNonNull(player);
      Objects.requireNonNull(account);
      Objects.requireNonNull(status.checkedAt());
      Objects.requireNonNull(status.detail());
      if (status.live() && !account.providerId().equals(status.providerId())) {
        throw new IllegalArgumentException("Wrong provider for account check");
      }
    }
  }

  record Snapshot(
      List<VerifiedAccount> accounts,
      List<AccountGrant> grants,
      List<Check> checks,
      Map<UUID, Instant> deadlines) {
    public Snapshot {
      accounts = List.copyOf(accounts);
      grants = List.copyOf(grants);
      checks = List.copyOf(checks);
      deadlines = Map.copyOf(deadlines);
    }

    public static Snapshot empty() {
      return new Snapshot(List.of(), List.of(), List.of(), Map.of());
    }
  }
}
