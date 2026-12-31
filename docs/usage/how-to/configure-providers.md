# Configure Twitch and YouTube

The channel examples below use the default public nomination mode.

## Configure Twitch

Create a Twitch application with access to the Helix API, then configure:

```yaml
providers:
  twitch:
    enabled: true
    client-id: "your-client-id"
    client-secret: "your-client-secret"
```

Players link their Twitch channel login, without the URL:

```text
/stream link twitch channel_login
```

Twitch becomes available for linking only when it is enabled and both credential
values are present. An incomplete configuration remains unavailable rather than
silently attempting provider calls.

## Configure YouTube

Enable the YouTube Data API for a Google Cloud project, create an API key, then
configure:

```yaml
providers:
  youtube:
    enabled: true
    api-key: "your-api-key"
```

Players may link a channel ID, `@handle`, channel URL, or direct live/watch URL.
A direct video URL covers only that stream. For a channel, StreamGuard looks for
a live video among its 50 newest public uploads, so an unlisted stream needs its
direct URL.

```text
/stream link youtube @channel
/stream link youtube https://www.youtube.com/watch?v=VIDEO_ID
```

YouTube becomes available for linking only when it is enabled and its API key is
present.

> [!IMPORTANT]
> These APIs report whether a public channel or video is live. They do not prove
> that the Minecraft player owns it. To require proof, keep these live checks
> enabled and [configure OAuth](verify-account-ownership.md).

## Tune Provider Traffic

Use separate cache times for positive and negative checks:

```yaml
verification:
  cache:
    live-seconds: 60
    offline-seconds: 120
```

Scheduled checks deduplicate identical links. Twitch checks and checks of known
YouTube videos are batched, and concurrent checks for the same link share one
lookup. Increase the cache times or `enforcement.recheck-interval-seconds` when
API quota is more important than immediate state changes.

Google gives each project 10,000 YouTube units a day by default. At the default
settings, checking up to 50 live players together costs about 60 units an hour.
Each player who is online with a linked channel but not live costs up to 60 units
an hour. StreamGuard makes no YouTube searches, which have a much smaller limit.

`verification.maximum-status-age-seconds` is a separate safety boundary: after
that age, an old provider observation no longer grants access even if provider
refreshes have failed. It does not expire manual administrator verification.

Restart the server after changing credentials. Use `/streamguard reload` for
ordinary configuration changes, but prefer a restart when diagnosing provider
initialization.
