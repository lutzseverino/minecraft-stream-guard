# Commands and Permissions

## Player Commands

Player commands can only be run by a player. In
[ownership mode](../how-to/verify-account-ownership.md), setup and link
send a private link. Confirm your Minecraft name before approving access
on Twitch or Google. Any supplied channel argument is ignored. Status lists the
player’s verified accounts and distinguishes shares.

| Command | Purpose |
| --- | --- |
| `/stream` or `/stream status` | Show the caller's link and verification state. |
| `/stream setup` | Open the configured provider picker. |
| `/stream link twitch <channel-login>` | In nomination mode, save a Twitch channel and immediately verify it. |
| `/stream link youtube <reference>` | In nomination mode, save a YouTube channel, handle, URL, or video and immediately verify it. |
| `/stream link <provider>` | In ownership mode, get a private link for Twitch or YouTube. |
| `/stream unlink <provider>` | Revoke your own verified account and all its shares. |
| `/stream verify` | Check eligible streams now. |
| `/stream cancel` | Cancel a channel chat prompt. |

## Administrator Commands

| Command | Permission | Purpose |
| --- | --- | --- |
| `/streamguard status <player>` | `streamguard.status.others` | Show another player's verification state. |
| `/streamguard bypass grant <player> [duration] [reason]` | `streamguard.bypass` | Grant a persistent or temporary bypass and notify the player if online. |
| `/streamguard bypass remove <player>` | `streamguard.bypass` | Remove a bypass. |
| `/streamguard verify <player> [reason]` | `streamguard.admin` | Mark a player manually verified until an administrator removes it. |
| `/streamguard unverify <player> [reason]` | `streamguard.admin` | Remove the current verification. |
| `/streamguard share add <provider> <owner> <player>` | `streamguard.admin` | Share the owner’s verified account. |
| `/streamguard share remove <provider> <owner> <player>` | `streamguard.admin` | Remove that share. |
| `/streamguard unlink <player> <provider>` | `streamguard.admin` | Revoke an owned account and all its shares. |
| `/streamguard reload` | `streamguard.reload` | Reload plugin configuration. |

Share and unlink require ownership mode. Use `twitch` or `youtube` and
UUIDs or player names known to the server. In offline mode, type the name of a
player who is offline exactly, including capitals. A share cannot be shared
again.

Durations accept seconds, minutes, hours, or days, using forms such as `30s`,
`20m`, `2h`, and `1d`. Omitting the duration creates a persistent bypass. The
configured maximum duration still applies.

## Permission Nodes

| Permission | Default | Purpose |
| --- | --- | --- |
| `streamguard.admin` | Operator | Administrative commands and all child permissions. |
| `streamguard.bypass` | Operator | Grant and remove bypasses. |
| `streamguard.reload` | Operator | Reload configuration. |
| `streamguard.status.others` | Operator | View another player's status. |
| `streamguard.bypass.always` | Disabled | Always bypass enforcement. |
