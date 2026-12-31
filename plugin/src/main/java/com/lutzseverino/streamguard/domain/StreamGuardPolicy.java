package com.lutzseverino.streamguard.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Optional;

public final class StreamGuardPolicy {

  private final EnumSet<GuardedAction> guardedActions;
  private final Duration gracePeriod;
  private final Duration firstTimeGrace;
  private final Duration maximumProviderStatusAge;

  public StreamGuardPolicy(EnumSet<GuardedAction> guardedActions, Duration gracePeriod) {
    this(guardedActions, gracePeriod, Duration.ofMinutes(3));
  }

  public StreamGuardPolicy(
      EnumSet<GuardedAction> guardedActions,
      Duration gracePeriod,
      Duration maximumProviderStatusAge) {
    this(guardedActions, gracePeriod, Duration.ZERO, maximumProviderStatusAge);
  }

  public StreamGuardPolicy(
      EnumSet<GuardedAction> guardedActions,
      Duration gracePeriod,
      Duration firstTimeGrace,
      Duration maximumProviderStatusAge) {
    this.firstTimeGrace = firstTimeGrace;
    this.guardedActions =
        guardedActions.isEmpty()
            ? EnumSet.noneOf(GuardedAction.class)
            : EnumSet.copyOf(guardedActions);
    this.gracePeriod = gracePeriod.isNegative() ? Duration.ZERO : gracePeriod;
    this.maximumProviderStatusAge =
        maximumProviderStatusAge.isNegative() ? Duration.ZERO : maximumProviderStatusAge;
  }

  public AccessDecision decide(
      GuardedAction action,
      PlayerAccessRecord accessRecord,
      SessionState session,
      boolean permissionBypass,
      Instant now) {
    if (!guardedActions.contains(action)) {
      return AccessDecision.allow(AccessDecision.Reason.ACTION_NOT_GUARDED);
    }
    if (permissionBypass) {
      return AccessDecision.allow(AccessDecision.Reason.BYPASS);
    }
    if (accessRecord
        .verificationStatusOptional()
        .filter(status -> status.grantsAccessAt(now, maximumProviderStatusAge))
        .isPresent()) {
      return AccessDecision.allow(AccessDecision.Reason.VERIFIED);
    }
    if (accessRecord.bypassGrantOptional().filter(grant -> grant.activeAt(now)).isPresent()) {
      return AccessDecision.allow(AccessDecision.Reason.BYPASS);
    }
    if (graceDeadline(session).filter(end -> !end.isBefore(now)).isPresent()) {
      return AccessDecision.allow(AccessDecision.Reason.GRACE_PERIOD);
    }
    return AccessDecision.deny();
  }

  public Optional<Instant> graceDeadline(SessionState session) {
    if (session == null || gracePeriod.isZero()) {
      return Optional.empty();
    }
    Duration remaining = firstTimeGrace.minus(session.playtimeAtJoin());
    Duration grace = remaining.compareTo(gracePeriod) > 0 ? remaining : gracePeriod;
    return Optional.of(session.joinedAt().plus(grace));
  }

  public GateState gateState(
      PlayerAccessRecord accessRecord, boolean permissionBypass, Instant now) {
    if (permissionBypass
        || accessRecord.bypassGrantOptional().filter(grant -> grant.activeAt(now)).isPresent()) {
      return GateState.BYPASSED;
    }
    if (accessRecord
        .verificationStatusOptional()
        .filter(status -> status.grantsAccessAt(now, maximumProviderStatusAge))
        .isPresent()) {
      return GateState.VERIFIED;
    }
    if (accessRecord.streamLinkOptional().isEmpty()) {
      return GateState.UNLINKED;
    }
    return GateState.NOT_LIVE;
  }
}
