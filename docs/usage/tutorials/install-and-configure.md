# Install and Configure StreamGuard

This tutorial starts with a new installation and ends with a player whose live
stream can be verified.

## Prerequisites

- Paper or Spigot 1.20.1 or newer
- Java 17 or newer
- Twitch Helix credentials, a YouTube Data API key, or both

## Install the Plugin

1. Download `StreamGuard-1.1.0.jar` from GitHub Releases.
2. Place it in the server's `plugins/` directory.
3. Start the server once.
4. Confirm that `plugins/StreamGuard/config.yml` and all three language files exist.
5. Stop the server before editing configuration.

## Configure a Provider

Enable Twitch by adding its Helix application credentials:

```yaml
providers:
  twitch:
    enabled: true
    client-id: "your-client-id"
    client-secret: "your-client-secret"
```

Or enable YouTube with a YouTube Data API key:

```yaml
providers:
  youtube:
    enabled: true
    api-key: "your-api-key"
```

Keep credentials out of source control and server logs. See
[configure providers](../how-to/configure-providers.md) for accepted link forms
and request-volume controls.

This tutorial uses the default mode, which checks whether a public channel
is live. To require players to confirm their Minecraft name and authorize
access through Twitch or Google, follow
[verify account ownership](../how-to/verify-account-ownership.md).

## Review the Game Policy

By default, unverified players can move, chat, and use commands. They can
also interact with the world for their first 30 minutes of server playtime
(`enforcement.first-time-grace-seconds`). Rejoining resumes the remaining
time with a minimum of two minutes per join (`enforcement.grace-period-seconds`).
Set the latter to zero to test blocking immediately.

Review `enforcement.unlinked`, `enforcement.not-live`, and every value under
`enforcement.blocked-actions` before opening the server to players.

Review `verification.maximum-status-age-seconds` as well. A provider result older
than this limit no longer grants access; manual administrator verification does
not expire through this setting.

Keep `/stream` and authentication commands in `commands.safe-while-unverified`
if either state disables general command use.

## Verify the Setup

1. Start the server and join as a new player without operator or bypass
   permissions. Check that chat explains the live stream requirement, shows
   the time available to play if any, and suggests `/stream setup`.
2. If the server uses AuthMe, log in. Choose your provider when the picker
   opens about a second later. If you close it, run `/stream setup` to reopen it.
3. Enter the requested channel reference in chat, or run
   `/stream link twitch <channel-login>` or `/stream link youtube <reference>`.
4. Start streaming, then run `/stream verify`.
5. Run `/stream status` and confirm the stream is reported live.
6. Stop the stream. Once the grace period has ended and a check reports the
   channel offline, try a guarded action. Confirm it is blocked and chat
   suggests `/stream verify`.

If the provider reports an error, verify the credentials and link format before
changing enforcement policy.
