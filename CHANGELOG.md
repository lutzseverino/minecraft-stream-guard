# Changelog

## 1.1.0

This release helps new players get started: they have time to set up, a menu that opens by itself, and messages in their own language. It also stops YouTube checks from using up Google's daily limit, and can make players prove that a channel is theirs.

### Upgrading from 1.0.0

Replace the jar and restart the server. Your settings, linked channels, bypasses, permissions and commands keep working. These things change unless you adjust them:

- **New players get 30 minutes before blocking starts.** This counts their total playtime on your server and applies even though the setting is not in your `config.yml` yet. To keep only the grace period on each join, add `first-time-grace-seconds: 0` under `enforcement`. If `grace-period-seconds` is `0`, there is still no grace at all.
- **The setup menu opens by itself** for players without a linked channel. `onboarding.enabled: false` stops that, but also turns off the `/stream setup` menu.
- **Players see messages in their Minecraft language**: English, Spanish or Catalan. The console and all other languages use `language.default-locale`, which is `es_ES` in a 1.0.0 configuration unless you changed it. Set it to `en_US` for English.
- **Your existing message files keep their old wording.** If you never edited them, delete `en_US.yml` and `es_ES.yml` in `plugins/StreamGuard/lang/` and restart to get the new texts. If you did edit them, check every language file, including the new `ca_ES.yml`.
- **The setup menu keeps the English text from your `config.yml`.** To translate it, remove `title` and every `name`, `lore` and `input-hint` under `onboarding.provider-picker`, then run `/streamguard reload`.
- **YouTube channel links find a live stream only among the channel's 50 newest public uploads.** For an older or unlisted stream, link its video URL instead.

### New

- **More time for new players.** During their first 30 minutes on the server, players can use the actions you normally block while they link a channel and go live. Leaving and rejoining keeps the remaining time. Your rules for movement, chat, commands and join kicks still apply.
- **Clearer guidance.** On joining, players who still need to go live see what to do, which command to use and how much time they have left. Messages about blocked actions name the next command too.
- **Catalan**, alongside English and Spanish. New installations use English for the console and for other languages.
- **Proof that a channel belongs to the player** (optional, off by default). Players confirm their Minecraft name in the browser and sign in with Twitch or Google.
  - Players use `/stream link <twitch|youtube>` and `/stream unlink <twitch|youtube>`.
  - Admins with `streamguard.admin` can share a verified channel with another player using `/streamguard share add <twitch|youtube> <owner> <player>`, stop sharing with `share remove`, or remove an account with `/streamguard unlink <player> <twitch|youtube>`.
  - It needs online mode or AuthMe, a public HTTPS address and your own Twitch or Google app. Once `oauth.enabled` is on, channels linked the old way no longer count, so players must link again.
  - It has not been tried with real Twitch or Google sign-ins yet. Follow the [setup guide](https://github.com/lutzseverino/minecraft-stream-guard/blob/main/docs/usage/how-to/verify-account-ownership.md) and test each provider with a real account before requiring it for everyone.
- **Bypass notice.** Online players are told when an admin grants them a bypass.

### Fixed

- Checking YouTube channels no longer uses YouTube searches. A few live players could use up Google's daily search limit, and live players then lost access.
- `/stream setup` opens again after the grace period. Before, the container rule blocked StreamGuard's own menu.
- Players can no longer keep moving items in a chest, villager trade or other window left open after their access ends. With `inventory-click: true`, dragging items and picking from the recipe book are now blocked too.
- Repeated blocked actions no longer flood chat. Players see at most one reminder every three seconds.
