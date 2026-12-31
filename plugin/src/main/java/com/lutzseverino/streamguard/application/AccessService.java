package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.domain.AccessDecision;
import com.lutzseverino.streamguard.domain.GateState;
import com.lutzseverino.streamguard.domain.GuardedAction;
import com.lutzseverino.streamguard.domain.SessionState;
import com.lutzseverino.streamguard.domain.StreamGuardPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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

  public boolean ownershipMode() {
    return access.ownershipMode();
  }

  public AccessDecision decide(
      UUID playerId, String playerName, GuardedAction action, boolean permissionBypass) {
    var view = access.forPlayer(playerId, playerName);
    var now = clock.instant();
    var session = graceSession(playerId, view);
    var decision =
        policy.decide(
            action, view.record(), session, view.identityAllowed() && permissionBypass, now);
    return !decision.allowed() && view.allowanceAt(now)
        ? AccessDecision.allow(AccessDecision.Reason.GRACE_PERIOD)
        : decision;
  }

  private SessionState graceSession(UUID playerId, EffectiveAccess.View view) {
    // Even an expired deadline suppresses join grace until a new live check clears it.
    return view.deadline() == null ? sessionRegistry.sessionFor(playerId) : null;
  }

  public GateState gateState(UUID playerId, String playerName, boolean permissionBypass) {
    var view = access.forPlayer(playerId, playerName);
    var now = clock.instant();
    return gateState(view, permissionBypass, now);
  }

  public record JoinAccess(GateState state, Duration remainingGrace) {}

  public JoinAccess joinAccess(UUID playerId, String playerName, boolean permissionBypass) {
    var view = access.forPlayer(playerId, playerName);
    Instant now = clock.instant();
    var remaining =
        policy
            .graceDeadline(graceSession(playerId, view))
            .filter(end -> end.isAfter(now))
            .map(end -> Duration.between(now, end))
            .orElse(Duration.ZERO);
    return new JoinAccess(gateState(view, permissionBypass, now), remaining);
  }

  private GateState gateState(EffectiveAccess.View view, boolean permissionBypass, Instant now) {
    GateState state =
        policy.gateState(view.record(), view.identityAllowed() && permissionBypass, now);
    return state != GateState.VERIFIED && view.allowanceAt(now) ? GateState.BYPASSED : state;
  }
}
