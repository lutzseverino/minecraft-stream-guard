package com.lutzseverino.streamguard.application;

import java.util.Optional;

public interface OAuthProvider {
  String authorize(String state, String challenge);

  Grant exchange(String code, String verifier);

  record Account(String id, String displayName) {}

  /** Closing revokes the grant, including when lookup or persistence failed. */
  interface Grant extends AutoCloseable {
    Optional<Account> account();

    @Override
    void close();
  }
}
