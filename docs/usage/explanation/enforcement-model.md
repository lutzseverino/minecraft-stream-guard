# Enforcement Model

StreamGuard separates stream verification from game policy. A provider answers
whether a link is live; it does not decide what a player may do in Minecraft.

## Player State

A player may be unlinked, linked but not live, live, manually verified, or
bypassed. Unlinked and not-live players have distinct movement, chat, command,
and join-kick settings. Live, manually verified, and bypassed players pass the
gate unless a newer state supersedes them.

## Guarded Actions

World-affecting events are classified separately from the player state. This is
why a server can allow movement and chat while blocking building, containers,
item transfer, crafting, trading, combat, buckets, and fire. The distinction
also keeps authentication and stream setup usable on strict servers.

## Join grace

By default, players can use guarded actions during their first 30 minutes
of playtime on the server. Minecraft tracks that time across visits. A player
who returns after playing for 10 minutes has 20 minutes left, however long
they were away. Every join still grants at least the ordinary two minutes,
so a player with 29 minutes played gets two minutes. These periods never add
together. Setting `enforcement.grace-period-seconds` to zero disables both.
Movement, chat, commands and join kicks follow their own rules throughout.

## Freshness and Failure

Verification is a time-sensitive observation, not permanent identity. Scheduled
rechecks refresh it, while caching and batching limit provider traffic. A saved
provider observation eventually becomes too old to grant access; manual
administrator verification remains durable. A provider failure is distinct from
a confirmed offline result and should not silently become an offline denial.
Slow results are discarded when a player has since changed their link or an
administrator has changed their state.

## Ownership and revocation

By default, players nominate a public channel. A live result alone cannot
prove control. With [OAuth enabled](../how-to/verify-account-ownership.md),
access, status, rechecks and the feed ignore nominations and use verified
accounts owned by or shared with the player. Any fresh live result qualifies.
Offline results and provider failures leave ownership and shares intact.

Ownership mode requires an authenticated session for live checks, feed
entries, verified access, manual verification, bypasses and revocation
allowances. Before login and after logout, StreamGuard treats the player as
unlinked. Time spent logging in counts against join grace. Operators can inspect
stored status even when a player is offline.

In ownership mode, StreamGuard evaluates `kick-on-join` at login. The
configured delay starts then and the kick applies only to that login.
AuthMe handles the login timeout. With ownership mode off, StreamGuard
evaluates kicks at join as usual.

Unlinking or replacing an account revokes its shares and checks. Removing a
share revokes only the recipient’s access to that account. If a revocation
takes away an authenticated player’s last fresh live account, they get exactly
two minutes of access. This allowance never advertises a live stream.
Rejoining, restarting or another revocation cannot extend it. After login,
the deadline suppresses both forms of join grace until a new eligible live
check clears it.

Bypasses are explicit operational exceptions. Temporary bypasses have a bounded
duration; persistent bypasses remain until removed. Reasons make administrator
decisions easier to audit.
