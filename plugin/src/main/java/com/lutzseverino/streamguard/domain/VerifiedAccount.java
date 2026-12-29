package com.lutzseverino.streamguard.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record VerifiedAccount(AccountId id, String displayName, UUID owner, Instant verifiedAt) {
  public VerifiedAccount {
    Objects.requireNonNull(id);
    Objects.requireNonNull(displayName);
    Objects.requireNonNull(owner);
    Objects.requireNonNull(verifiedAt);
  }
}
