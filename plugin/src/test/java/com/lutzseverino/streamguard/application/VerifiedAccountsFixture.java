package com.lutzseverino.streamguard.application;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lutzseverino.streamguard.application.VerifiedAccountLedger.Result;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.util.UUID;

public final class VerifiedAccountsFixture {
  public static final UUID OWNER = new UUID(0, 1);
  public static final UUID GUEST = new UUID(0, 2);
  public static final UUID OPERATOR = new UUID(0, 3);
  public static final AccountId TWITCH = new AccountId(StreamProviderId.TWITCH, "123");
  public static final AccountId YOUTUBE = new AccountId(StreamProviderId.YOUTUBE, "UCexample");

  private VerifiedAccountsFixture() {}

  public static void populate(VerifiedAccountLedger ledger) {
    assertEquals(Result.SUCCESS, ledger.link(OWNER, TWITCH, "Alex"));
    assertEquals(Result.SUCCESS, ledger.link(OWNER, YOUTUBE, "Alex"));
    assertEquals(Result.SUCCESS, ledger.grant(TWITCH, GUEST, OPERATOR));
  }
}
