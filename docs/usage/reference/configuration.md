# Configuration Reference

The canonical defaults live in `plugin/src/main/resources/config.yml`. Values below are
grouped by their top-level configuration section.

## `language`

| Setting | Meaning |
| --- | --- |
| `default-locale` | Catalog for the console and unsupported client languages, `es_ES` by default. |
| `fallback-locale` | Catalog used when a message is missing, `en_US` by default. |

StreamGuard reads the recipient's Minecraft language when sending a message.
Client locales starting with `es` use `es_ES`, `ca` or `val` use `ca_ES`, and
`en` uses `en_US`. All other clients use `language.default-locale`. When an
administrator grants a bypass, the administrator and the player each receive
the reply in their own language. The browser linking flow uses the language
selected when the player requested the link.

Message catalogs live under `plugins/StreamGuard/lang/` and accept MiniMessage
formatting. The plugin preserves installed catalogs and fills missing keys
from the same bundled language. To pick up revised wording, remove the old
entries from the installed catalog and run `/streamguard reload`.

## `enforcement`

`grace-period-seconds` gives players 120 seconds of guarded actions on each
join by default. `first-time-grace-seconds` gives new players 1800 seconds
(30 minutes) of total server playtime to link a channel and go live. Each
join uses whichever is longer, the ordinary grace or the time left from
those 30 minutes. Time offline costs nothing. Both settings treat negative
values as zero.

Set `first-time-grace-seconds` to zero for ordinary grace only. Setting
`grace-period-seconds` to zero disables both. The separate
[revocation allowance](../explanation/enforcement-model.md#ownership-and-revocation)
still applies.

Players who still need to go live see one chat message on join, or at login
in ownership mode. It points to `/stream setup` for an unlinked account or
`/stream verify` for a linked one. The time shown is the remaining grace
period, capped at the join kick delay if a kick is scheduled. The message
rounds down to whole minutes, or whole seconds below a minute. It omits
the time if less than one second remains.
Verified players and players with a bypass skip this message.

Blocked actions show the same next command at most once every three seconds
per player. Every attempt is still blocked. Movement, chat, commands and
join kicks use their own rules even during the grace period.

`recheck-interval-seconds` controls scheduled stream refreshes. The `unlinked`
and `not-live` sections each configure `kick-on-join`, `kick-delay-seconds`,
`allow-movement`, `allow-chat`, and `allow-commands`.

`blocked-actions` contains Boolean switches for:

- `block-break`, `block-place`, and `block-interact`
- `container-open`, `item-pickup`, `item-drop`, and `inventory-click`
- `crafting` and `villager-trading`
- `entity-damage` and `entity-interact`
- `buckets` and `fire`

A value of `true` means the action is blocked when the player's gate state is
enforced. `container-open` and `villager-trading` also block moving items in a
window that was already open when access ended. Test inventory settings
carefully: broad inventory blocking can also affect benign menus.

## `verification`

`cache.live-seconds` and `cache.offline-seconds` independently control
provider-result cache lifetimes. Errors are not cached as offline results.

`maximum-status-age-seconds` limits how long a saved provider observation can
grant access. Once stale, the player must receive a fresh provider result. Manual
administrator verification remains durable and is not expired by this limit.

## `onboarding`

`enabled` controls both `/stream setup` and the automatic provider picker.
The picker opens once about a second after the entry message. On AuthMe
servers the delay starts at login, even when ownership mode is off and the
message appears at join. The player must still be unlinked in the same
login with no other window open. The picker stays closed if a join kick is
scheduled or no provider is available. Players can close it and use
`/stream setup` later.

`provider-picker` controls the title, row count, filler, cancel item, and
each provider button. Item definitions accept
`material`, `name`, `lore`, `custom-model-data`, and `glow`; buttons also accept
`enabled`, `slot`, and `input-hint`.

The picker uses the player's language for the title, button names,
descriptions and input hints. Each explicit `title`, `name`, `lore` or
`input-hint` in `config.yml` takes precedence, including English text from
older installations. Remove those fields to use the translations and keep
the layout settings. Use `lore: []` to hide a description. In ownership
mode the default provider description prompts players to verify their account.

`chat-input` controls `timeout-seconds`, `max-length`, `cancel-keyword`, and
`verify-after-link`. Inventory slots are zero-based Bukkit slots and must fit
within the configured row count.

## `oauth`

| Setting | Meaning |
| --- | --- |
| `enabled` | Require verified accounts and enable linking. Defaults to false. |
| `origin` | Public HTTPS origin without a path or trailing slash. |
| `cookie-name` | Unique cookie base name starting with `__Host-`. StreamGuard appends `-twitch` or `-youtube`. |
| `enrollment-file` | External JSON file holding OAuth client credentials and callback URLs. |

The last three values default to empty. See
[verify account ownership](../how-to/verify-account-ownership.md) for setup.
OAuth shares the listener address and port even with the feed disabled.
The provider picker sends a private link to a player confirmation page
and ignores chat input settings.
Invalid OAuth settings or enrollment disable new links while enforcement
continues.

## `web.live-feed`

| Setting | Meaning |
| --- | --- |
| `enabled` | Starts the embedded HTTP feed; disabled by default. |
| `bind-host` | Listen address; defaults to loopback. |
| `port` | Listen port. |
| `path` | Feed request path. |
| `update-interval-seconds` | Snapshot refresh interval. |
| `metadata-cache-seconds` | Provider metadata cache lifetime. |
| `cors.allowed-origins` | Exact browser origins allowed to read the feed. |

See [publish the live feed safely](../how-to/publish-live-feed.md) before exposing
the endpoint beyond the host.

## `commands.safe-while-unverified`

Command labels and prefixes allowed when a state has `allow-commands: false`.
Keep StreamGuard setup/status and any login plugin commands required before a
player can authenticate.

## `bypass`

| Setting | Meaning |
| --- | --- |
| `ops-bypass-by-default` | Lets operators bypass enforcement. |
| `allow-temporary-bypass` | Allows duration-bearing bypass grants. |
| `max-temporary-bypass-minutes` | Maximum temporary duration; non-positive disables the limit. |

## `providers`

Twitch accepts `enabled`, `client-id`, and `client-secret`. YouTube accepts
`enabled` and `api-key`. A provider is linkable only when enabled with all of its
required credentials. Both bundled providers are disabled by default. Enabling
one with incomplete credentials logs a warning and leaves it unavailable. Keep
credentials out of version control.

In ownership mode a provider must also be enrolled for OAuth. See
[configure providers](../how-to/configure-providers.md) for live checks.
