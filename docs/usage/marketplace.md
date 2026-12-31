# StreamGuard

StreamGuard is a survival-server guardrail for communities that want world interaction gated behind
live stream verification.

Unverified players can be allowed to move, chat, and use safe commands, or they can be frozen,
command-limited, or kicked. World-affecting actions are configured separately, so each server can
choose how strict the live requirement should be.

By default, StreamGuard checks whether a public channel is live and trusts players to name
their own channel. Servers can enable [ownership verification](#ownership-verification) to have
players prove a channel is theirs by signing in with Twitch or Google.

## Server Target

- Paper/Spigot `1.20.1+`
- Java `17+`
- Classic `plugin.yml`
- No NMS or CraftBukkit internals

## Player Flow

Players manage their stream link from the server:

```text
/stream setup
/stream status
/stream link twitch <channel-login>
/stream link youtube <channel-id-or-@handle>
/stream verify
/stream cancel
```

Admins manage access, manual verification, and bypasses:

```text
/streamguard status <player>
/streamguard bypass grant <player> [duration] [reason]
/streamguard bypass remove <player>
/streamguard verify <player> [reason]
/streamguard unverify <player> [reason]
/streamguard reload
```

Bypass durations support `s`, `m`, `h`, and `d` suffixes, such as `30m` or `2h`. Temporary bypasses
are limited to 4 hours unless you raise `bypass.max-temporary-bypass-minutes`. Omitting the duration
grants a persistent bypass.

## Configuration

`config.yml` separates player state rules from world-affecting action rules.

- `enforcement.first-time-grace-seconds` gives new players 30 minutes of total server playtime
  to link a channel and go live by default. Reconnecting resumes the remaining time.
- `enforcement.grace-period-seconds` sets the minimum grace on each join (120 seconds by default).
  Set it to zero to disable both forms of join grace.
- `enforcement.unlinked` controls players who have not linked a stream account.
- `enforcement.not-live` controls linked players who are not currently live.
- `enforcement.blocked-actions` controls block break/place, containers, pickup/drop, crafting,
  trading, entity damage/interact, buckets, fire, and other guarded interactions.
- `verification.cache` controls how long recent live and offline provider results are reused.
- `verification.maximum-status-age-seconds` stops stale provider observations from granting access;
  manual administrator verification remains durable.
- `onboarding.enabled` opens the provider picker for unlinked players after the entry message
  when a provider is available and no join kick is scheduled. Use `/stream setup` to reopen it.
- `onboarding.provider-picker` controls the chest GUI title, rows, filler item, cancel item, and
  provider buttons.
- `onboarding.chat-input` controls chat input timeout, max length, cancel keyword, and whether to
  verify immediately after linking.
- `web.live-feed` controls the optional live feed API, CORS origins, refresh interval, and provider
  metadata cache for the companion site.
- `commands.safe-while-unverified` keeps commands such as `/stream`, `/login`, and `/register`
  usable when command blocking is enabled.
- `bypass.ops-bypass-by-default` lets operators skip enforcement and is on by default, so test with a
  player who is not an operator.
- `language.default-locale` sets the language for the console and for players whose Minecraft language
  is not English, Spanish, or Catalan. It defaults to Spanish (`es_ES`); use `en_US` for English.
  Other players see messages in their own language.

Each state can independently allow or block movement, chat, commands, and kick-on-join. Scheduled
rechecks are deduplicated by provider/link; Twitch checks and direct YouTube video checks are
batched before provider calls.

## Providers

Twitch verification uses the Helix streams API with:

```yaml
providers:
  twitch:
    enabled: true
    client-id: ""
    client-secret: ""
```

YouTube verification uses the YouTube Data API with:

```yaml
providers:
  youtube:
    enabled: true
    api-key: ""
```

YouTube links accept a channel ID, `@handle`, channel URL, or direct live/watch URL. Channel links
find public streams only. A direct video URL covers only that stream.

Both bundled providers are disabled by default. A provider becomes linkable only after it is enabled
with all required credentials. Set one up before opening the server: actions are blocked from the
first start, and players can't link until a provider is ready.

Provider identity is modeled as data, not as a closed enum. A future provider, such as Discord
streaming presence, can add an infrastructure adapter and register its provider ID without changing
the core access policy.

## Ownership Verification

Ownership verification is off by default. When `oauth.enabled` is on, only accounts that players
have verified count, and channels they named before no longer do. Players link without typing a
channel, then confirm their Minecraft name in the browser and sign in:

```text
/stream link <twitch|youtube>
/stream unlink <twitch|youtube>
```

Admins can share a verified account with another player, such as for a joint channel, or remove it:

```text
/streamguard share add <twitch|youtube> <owner> <player>
/streamguard share remove <twitch|youtube> <owner> <player>
/streamguard unlink <player> <twitch|youtube>
```

It needs online mode or AuthMe, a public HTTPS address, and your own Twitch or Google OAuth app, as
well as the provider credentials above. Follow the
[setup guide](https://github.com/lutzseverino/minecraft-stream-guard/blob/main/docs/usage/how-to/verify-account-ownership.md)
and test each provider with a real account before requiring it for everyone.

## Companion Site

The optional [live wall](https://github.com/lutzseverino/minecraft-stream-guard/tree/main/site) shows
the currently live players as a fullscreen web page. You build and host it yourself. It reads
StreamGuard's `/api/live` feed, which is off until you enable `web.live-feed`. See
[how to publish the feed](https://github.com/lutzseverino/minecraft-stream-guard/blob/main/docs/usage/how-to/publish-live-feed.md).

## Support

StreamGuard is free and open source. If it helps your server, you can support development on
[Ko-fi](https://ko-fi.com/lutzseverino).

## Links

- Source: https://github.com/lutzseverino/minecraft-stream-guard
- Companion site: https://github.com/lutzseverino/minecraft-stream-guard/tree/main/site
- Support development: https://ko-fi.com/lutzseverino

## License

StreamGuard is licensed under GPL-3.0-only.
