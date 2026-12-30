package com.lutzseverino.streamguard.domain;

import java.util.Objects;

public record AccountId(StreamProviderId providerId, String value) {
  public AccountId {
    Objects.requireNonNull(providerId);
    if (providerId.equals(StreamProviderId.MANUAL)
        || value == null
        || value.isBlank()
        || !value.equals(value.trim())) {
      throw new IllegalArgumentException("Expected a stable provider account ID");
    }
  }

  public StreamLink streamLink() {
    return new StreamLink(providerId, value, true);
  }
}
