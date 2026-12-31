# Verified accounts

Share one `VerifiedAccountLedger` per data directory. Give it a
`JsonVerifiedAccountStore`, the predicate `id -> logins.current(id).isPresent()`
from `LinkSessions`, the clock and the same maximum status age as the access
policy. Pass one
`EffectiveAccess(playerRepository, ownershipMode, ledger)` to `AccessService`,
`StreamService` and `LiveFeedService`. Mode defaults to off. With it on,
nominations are ignored and `StreamService.link` throws `IllegalStateException`.

The listener reads `Statistic.PLAY_ONE_MINUTE` once per join (20 ticks per
second). `SessionRegistry` keeps that playtime and the join time in memory.
`StreamGuardPolicy` uses the longer of ordinary grace and the unused part
of the first 30 minutes of playtime. Zero ordinary grace disables both.

In ownership mode, until login and after logout, `EffectiveAccess` returns
an empty player record and ignores permission bypasses and revocation
allowances. The listener records the join at `HIGHEST` priority before
`LinkSessions` authenticates online-mode joins at `MONITOR`. Time spent
logging in counts against grace. The entry message, join kick and automatic
picker wait for authentication. Delayed actions recheck the same login.
`StreamService.storedStatus` lets operators inspect the saved state even
when the player is offline.

## Ledger operations

`AccountId` pairs a provider with its stable ID. Display names can change.
`account(id)` returns the verified owner record, `grants(id)` lists shares and
`eligible(player)` returns owned and shared accounts with their actual owners.

| Operation | Effect |
| --- | --- |
| `link(player, id, displayName)` | Call only after proof. Refresh the same account or replace the player's previous account on that provider. Other providers stay linked. |
| `grant(id, player, operator)` | Share a verified account. The caller checks permission. A null operator means console. |
| `removeGrant(id, player, operator)` | Revoke just that player's share. |
| `unlink(player, provider)` | Revoke the player's owned account on that provider. |
| `invalidate(id)` | Report a confirmed provider-side revocation. |

Mutations return `SUCCESS`, `TAKEN` for another owner's account, `NOT_FOUND`
for a missing target or `STORAGE_FAILURE` for an unreadable ledger or failed
write. A failed operation leaves the last commit intact. The ledger keeps no
user tokens, so it cannot detect provider revocation continuously.

## Checks and revocation

`StreamService.verifyAll` checks distinct eligible links of authenticated
players in one round. The ledger checks authentication again before saving
results. The feed checks it before and after the metadata lookup. Use
`AccountId.streamLink()` to preserve the stable ID in provider and cache keys.
Twitch uses `user_id` and the feed requires the returned `user_login`. YouTube
uses the channel ID. Any live result qualifies. If none is live and a result is
unavailable, the previous status keeps its original age. Offline or failed
checks never revoke ownership or grants.

Replacement, unlink and invalidation remove the account, all its grants and
their checks together. A late check cannot restore a revoked link. Each player
authenticated at revocation gets exactly two minutes of access if they lose
their last eligible link with a fresh live status. If another eligible account
is still live and fresh, no deadline is recorded. Removing a grant applies the
same rule to its recipient. The allowance never advertises a live stream.

The deadline stays recorded even after it expires. Reconnecting, restarting,
linking an offline account or further revocations cannot reset or extend it.
After login, a recorded deadline suppresses both forms of join grace. Bypasses,
operator verification and eligible live accounts still allow access. A later check
that records an eligible account as live clears the player's deadline in the
same write, so losing the last fresh live link again starts a full two minutes.
With ownership mode off, join grace is unchanged.

## Storage

`VerifiedAccountStore.Snapshot` is UTF-8 JSON in `verified-accounts.json`
beside `data.yml`. It holds `accounts` with owner and verification time,
`grants` with recipient, operator and grant time, `checks` per player and
account, and `deadlines` keyed by player UUID. Times are ISO-8601 instants.
Writes use a temporary file and atomic replacement. A missing file starts
empty. An unreadable or invalid file disables eligibility and writes for that
ledger instance. Reopen after repair.

Tests can call `VerifiedAccountsFixture.populate(ledger)` for one owner on both
providers and a guest sharing the Twitch account.
