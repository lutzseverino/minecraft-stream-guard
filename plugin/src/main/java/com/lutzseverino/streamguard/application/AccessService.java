package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.domain.AccessDecision;
import com.lutzseverino.streamguard.domain.GateState;
import com.lutzseverino.streamguard.domain.GuardedAction;
import com.lutzseverino.streamguard.domain.StreamGuardPolicy;
import java.time.Clock;
import java.util.UUID;

public final class AccessService {

  private final EffectiveAccess access;
  private final SessionRegistry sessionRegistry;
  private final StreamGuardPolicy policy;
  private final Clock clock;

  public AccessService(
      PlayerAccessRepository repository,
      SessionRegistry sessionRegistry,
      StreamGuardPolicy policy,
      Clock clock) {
    this(new EffectiveAccess(repository, false, null), sessionRegistry, policy, clock);
  }

  public AccessService(
      EffectiveAccess access,
      SessionRegistry sessionRegistry,
      StreamGuardPolicy policy,
      Clock clock) {
    this.access = access;
    this.sessionRegistry = sessionRegistry;
    this.policy = policy;
    this.clock = clock;
  }

  public AccessDecision decide(
      UUID playerId, String playerName, GuardedAction action, boolean permissionBypass) {
    var view = access.forPlayer(playerId, playerName);
    var now = clock.instant();
    var decision =
        policy.decide(
            action, view.record(), sessionRegistry.sessionFor(playerId), permissionBypass, now);
    return !decision.allowed() && view.allowanceAt(now)
        ? AccessDecision.allow(AccessDecision.Reason.GRACE_PERIOD)
        : decision;
  }

  public GateState gateState(UUID playerId, String playerName, boolean permissionBypass) {
    var view = access.forPlayer(playerId, playerName);
    var now = clock.instant();
    GateState state = policy.gateState(view.record(), permissionBypass, now);
    return state != GateState.VERIFIED && view.allowanceAt(now) ? GateState.BYPASSED : state;
  }
}
