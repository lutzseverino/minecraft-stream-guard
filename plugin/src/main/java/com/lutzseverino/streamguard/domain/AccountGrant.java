package com.lutzseverino.streamguard.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record AccountGrant(AccountId account, UUID player, UUID grantedBy, Instant grantedAt) {
  public AccountGrant {
    Objects.requireNonNull(account);
    Objects.requireNonNull(player);
    Objects.requireNonNull(grantedAt);
  }
}
