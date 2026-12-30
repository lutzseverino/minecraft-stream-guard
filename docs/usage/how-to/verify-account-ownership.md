# Verify account ownership

Use OAuth when players must prove they control a Twitch or YouTube channel.
Real provider consent has not been exercised. Test each provider with a real
account before requiring ownership for everyone.

## Prepare the server

1. Use AuthMe or run the server in online mode. With AuthMe installed,
   players must complete an AuthMe login even on an online-mode server.
   Without AuthMe, an online-mode join authenticates the player. Offline mode
   without AuthMe leaves everyone unlinked, even players with saved accounts.
2. [Configure live checks](configure-providers.md) for each provider.
   OAuth proves control once. StreamGuard still needs the ordinary provider
   credentials to check whether the channel is live.
3. Keep `login`, `register` and `stream` in `commands.safe-while-unverified`.
   Before login the unlinked movement, chat and command rules apply.
   StreamGuard evaluates `kick-on-join` at login, so allow enough time
   after login for players to link an account. AuthMe handles login timeouts.

## Register the apps

Choose a public HTTPS origin. Replace `https://link.example.org` in every
example with that origin. The registered callback and the enrollment file
must match exactly, including case and the absence of a trailing slash.

- In the Twitch developer console, register a confidential application.
  Add `https://link.example.org/oauth/twitch/callback` as its OAuth redirect
  URL. Copy the client ID and generate a client secret. The login requests
  the `openid` scope.
- In Google Cloud, enable YouTube Data API v3 for your project. Configure
  the OAuth consent screen and audience, including test users while testing.
  Allow the YouTube read-only scope
  (`https://www.googleapis.com/auth/youtube.readonly`). Create an OAuth
  client of type **Web application** and add
  `https://link.example.org/oauth/youtube/callback` as an authorized redirect
  URI. Copy the client ID and secret.

## Store the enrollment

Create a UTF-8 JSON file outside the plugin folder and outside any Git
checkout. Give the server process user ownership and owner-only permissions
(`0600` on Unix). Keep it out of source control. Omit a provider entirely if
you do not use it.

```json
{
  "twitch": {
    "clientId": "TWITCH_CLIENT_ID",
    "clientSecret": "TWITCH_CLIENT_SECRET",
    "redirectUri": "https://link.example.org/oauth/twitch/callback"
  },
  "youtube": {
    "clientId": "GOOGLE_CLIENT_ID",
    "clientSecret": "GOOGLE_CLIENT_SECRET",
    "redirectUri": "https://link.example.org/oauth/youtube/callback"
  }
}
```

## Route the four paths

Terminate HTTPS at a reverse proxy on the same host. Forward only the methods
and exact paths below to the loopback HTTP listener at `127.0.0.1:8127` or the
configured `web.live-feed.bind-host` and `port`.

| Path | Allowed methods |
| --- | --- |
| `/oauth/twitch/start` | GET and POST |
| `/oauth/youtube/start` | GET and POST |
| `/oauth/twitch/callback` | GET only |
| `/oauth/youtube/callback` | GET only |

Keep the listener private. Forward paths, query strings, cookies and the
POST form body and `Content-Type` unchanged. Preserve redirects and
`Set-Cookie` headers on responses. Keep query strings, request and response
bodies, and cookies out of logs at every layer. Disable caching for these
routes. The live feed can stay disabled.

Set the following in `config.yml`, using your own enrollment path and a
unique cookie base name beginning with `__Host-`.

```yaml
oauth:
  enabled: true
  origin: "https://link.example.org"
  cookie-name: "__Host-streamguard"
  enrollment-file: "/etc/streamguard/enrollment.json"
```

Run `/streamguard reload`. Invalid settings or enrollment leave ownership
enforcement active and linking unavailable. Correct the field named in the
log and reload again. Existing public nominations no longer qualify.

## Link and check an account

1. After logging in, choose a provider in `/stream setup` or type
   `/stream link twitch` or `/stream link youtube`.
2. Open the private link in chat. Never share it. Check the Minecraft player
   name and provider on the confirmation page. If the name is not yours or
   the provider is wrong, close the page.
3. Select **Continue** and approve access in the same browser on Twitch or
   Google (for YouTube). Check the player name and provider on the result page.
   If linking fails, check Minecraft chat for details.

You can open Twitch and YouTube links in the same browser and finish in
either order. A new link replaces only the previous link for that provider.
Logging out, leaving or reloading ends both attempts.

Finish each link within ten minutes of its command. Opening the page or
selecting **Continue** does not restart the timer. Run the command again
for a new link.

StreamGuard requests revocation of the user token after linking and never
keeps it. A failed revocation logs a warning. A successful link triggers a
live check. Use `/stream status` to see owned and shared accounts and
`/stream verify` to check again. Live checks, feed entries and access through
verified accounts or bypasses require a current login.

## Share or revoke access

The owner must verify the account first. An operator with
`streamguard.admin` can then share it with another player. Use UUIDs or
names known to the server.

```text
/streamguard share add twitch <owner> <player>
/streamguard share remove twitch <owner> <player>
```

Removing a share affects only that recipient. Owners can run
`/stream unlink twitch`. Operators can run
`/streamguard unlink <player> twitch`. Substitute `youtube` for YouTube.
Unlinking or replacing an account removes all its shares and live checks.
Other providers remain linked. An authenticated player who loses their last
fresh live account gets [two minutes of access](../explanation/enforcement-model.md).
