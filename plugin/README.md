# StreamGuard plugin

A Paper/Spigot plugin that gates survival interactions on live Twitch or YouTube
streams. Domain policy and application services stay independent of Bukkit,
HTTP and provider adapters; the bootstrap package composes them.

## Development

Follow the [shared setup and validation guide](../docs/development/README.md)
and [contribution instructions](../CONTRIBUTING.md). From `plugin/`:

```sh
./mvnw --batch-mode --no-transfer-progress verify
```

The Maven wrapper pins Maven 3.9.16. JDK 21 builds Java 17 bytecode; verification
checks dependency convergence, Spotless, compiler warnings, JUnit/ArchUnit tests
and jar shading. Output is `target/StreamGuard-<version>.jar`.

## Configuration and integration

The plugin runs on Paper/Spigot 1.20.1+ with Java 17+. The generated
`plugins/StreamGuard/config.yml` keeps providers and the live feed disabled until
configured. See the [configuration reference](../docs/usage/reference/configuration.md),
[commands and permissions](../docs/usage/reference/commands-and-permissions.md)
and [architecture](../docs/development/architecture.md).

The companion [site](../site/README.md) consumes `/api/live`. By default, the
plugin does not check that a channel belongs to the player. Turn on
[ownership verification](../docs/usage/how-to/verify-account-ownership.md) to
require a Twitch or Google sign-in.

## Releases

An annotated tag such as `v1.2.3` publishes the jar to GitHub, Modrinth and
Hangar. See [versioning](../docs/usage/reference/versioning.md).

## License

[GNU General Public License v3.0 only](LICENSE)
