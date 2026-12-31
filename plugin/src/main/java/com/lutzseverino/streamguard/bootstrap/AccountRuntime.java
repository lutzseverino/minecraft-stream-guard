package com.lutzseverino.streamguard.bootstrap;

import com.lutzseverino.streamguard.application.EffectiveAccess;
import com.lutzseverino.streamguard.application.OAuthLinking;
import com.lutzseverino.streamguard.application.OAuthProvider;
import com.lutzseverino.streamguard.application.PlayerAccessRepository;
import com.lutzseverino.streamguard.application.StreamProviderRegistry;
import com.lutzseverino.streamguard.application.VerifiedAccountLedger;
import com.lutzseverino.streamguard.config.SettingsReader;
import com.lutzseverino.streamguard.config.StreamGuardSettings;
import com.lutzseverino.streamguard.config.StreamGuardSettings.OAuth;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.infrastructure.JsonVerifiedAccountStore;
import com.lutzseverino.streamguard.infrastructure.OAuthHttpHandler;
import com.lutzseverino.streamguard.infrastructure.OAuthProviders;
import com.lutzseverino.streamguard.platform.bukkit.BukkitAccounts;
import com.lutzseverino.streamguard.platform.bukkit.BukkitLiveFeedServer;
import com.lutzseverino.streamguard.platform.bukkit.BukkitMessages;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/** Enforcement follows the switch even when OAuth cannot accept attempts. */
final class AccountRuntime {
  final StreamGuardSettings settings;
  final VerifiedAccountLedger ledger;
  private final Map<StreamProviderId, OAuthProvider> providers;
  private final OAuthLinking.Sessions sessions;
  private BukkitLiveFeedServer server;
  private volatile OAuthLinking linking;

  AccountRuntime(
      StreamGuardSettings settings,
      VerifiedAccountLedger ledger,
      Map<StreamProviderId, OAuthProvider> providers,
      OAuthLinking.Sessions sessions) {
    this.settings = settings;
    this.ledger = ledger;
    this.providers = providers;
    this.sessions = sessions;
  }

  static AccountRuntime open(
      SettingsReader reader,
      Path directory,
      OAuthLinking.Sessions sessions,
      Clock clock,
      Logger logger) {
    boolean ownership = reader.bool("oauth.enabled", false);
    OAuth oauth;
    Map<StreamProviderId, OAuthProvider> providers;
    try {
      oauth = OAuth.load(reader);
      providers = OAuthProviders.load(oauth, directory, logger);
    } catch (IllegalArgumentException invalid) {
      // Both validators report only the field, never its configured value.
      logger.severe(invalid.getMessage());
      oauth = new OAuth(false, "", "", "");
      providers = Map.of();
    }
    var settings = StreamGuardSettings.load(reader, oauth);
    var ledger =
        ownership
            ? new VerifiedAccountLedger(
                new JsonVerifiedAccountStore(directory),
                id -> sessions.current(id).isPresent(),
                clock,
                settings.verification().maximumStatusAge())
            : null;
    return new AccountRuntime(settings, ledger, providers, sessions);
  }

  EffectiveAccess access(PlayerAccessRepository repository) {
    return new EffectiveAccess(repository, ledger != null, ledger);
  }

  BukkitAccounts start(
      BukkitLiveFeedServer server,
      Clock clock,
      OAuthLinking.Listener listener,
      BukkitMessages messages,
      StreamProviderRegistry registry) {
    this.server = server;
    OAuthHttpHandler handler = null;
    if (settings.oauth().enabled()) {
      linking =
          new OAuthLinking(
              clock,
              sessions,
              (player, name, provider, id, display) ->
                  switch (ledger.link(player, new AccountId(provider, id), display)) {
                    case SUCCESS -> OAuthLinking.Commit.LINKED;
                    case TAKEN -> OAuthLinking.Commit.TAKEN;
                    default -> OAuthLinking.Commit.FAILED;
                  },
              listener,
              providers,
              settings.language().defaultLocale());
      handler = new OAuthHttpHandler(settings.oauth(), linking, messages.catalog()::page);
    }
    if (!server.start(handler)) {
      handler = null;
    }
    return ledger == null
        ? null
        : new BukkitAccounts(ledger, messages, sessions, handler, registry, providers.keySet());
  }

  void invalidate(UUID id) {
    if (linking != null) {
      linking.invalidate(id);
    }
  }

  void stop() {
    if (linking != null) {
      linking.shutdown();
    }
    if (server != null) {
      server.stop();
    }
    if (ledger != null) {
      ledger.close();
    }
  }
}
