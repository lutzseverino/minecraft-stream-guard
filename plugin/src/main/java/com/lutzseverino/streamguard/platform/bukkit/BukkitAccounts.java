package com.lutzseverino.streamguard.platform.bukkit;

import com.lutzseverino.streamguard.application.OAuthLinking;
import com.lutzseverino.streamguard.application.StreamProviderRegistry;
import com.lutzseverino.streamguard.application.VerifiedAccountLedger;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.domain.VerifiedAccount;
import com.lutzseverino.streamguard.i18n.MessageService;
import com.lutzseverino.streamguard.infrastructure.OAuthHttpHandler;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;

public final class BukkitAccounts {
  static final List<String> PROVIDERS = List.of("twitch", "youtube");
  private final VerifiedAccountLedger ledger;
  private final MessageService messages;
  private final OAuthHttpHandler handler;
  private final List<String> linkable;
  private final OAuthLinking.Sessions sessions;

  public BukkitAccounts(
      VerifiedAccountLedger ledger,
      MessageService messages,
      OAuthLinking.Sessions sessions,
      OAuthHttpHandler handler,
      StreamProviderRegistry registry,
      Set<StreamProviderId> enrolled) {
    this.ledger = ledger;
    this.messages = messages;
    this.sessions = sessions;
    this.handler = handler;
    linkable =
        handler == null
            ? List.of()
            : enrolled.stream()
                .filter(registry::linkable)
                .map(StreamProviderId::value)
                .sorted()
                .toList();
  }

  List<String> linkable() {
    return linkable;
  }

  private String locale(CommandSender sender) {
    return messages.linkLocale(sender instanceof Player player ? player.locale().toString() : "");
  }

  private void send(CommandSender sender, String key, Map<String, String> values) {
    sender.sendMessage(messages.legacy(locale(sender), "stream.link." + key, values));
  }

  void usage(CommandSender sender, boolean admin) {
    send(sender, admin ? "admin-usage" : "usage", Map.of());
  }

  void unavailable(Player player) {
    send(player, "unavailable", Map.of("command", "/stream setup"));
  }

  String button(Player player, StreamProviderId provider) {
    return messages.legacy(
        locale(player), "stream.link.button", Map.of("provider", provider.displayName()));
  }

  void start(Player player, StreamProviderId provider) {
    if (!linkable.contains(provider.value())) {
      send(player, "unavailable", Map.of("command", "/stream link " + provider.value()));
      return;
    }
    String locale = locale(player);
    handler
        .create(player.getUniqueId(), player.getName(), provider, locale)
        .ifPresentOrElse(
            url ->
                clickable(
                    player,
                    messages.legacy(
                        locale,
                        "stream.link.start",
                        Map.of("url", url, "provider", provider.displayName())),
                    url),
            () -> send(player, "login", Map.of("command", "/stream link " + provider.value())));
  }

  // The plugin relocates Adventure. Use the server's chat bridge at the API boundary.
  @SuppressWarnings("deprecation")
  private static void clickable(Player player, String message, String url) {
    var parts = TextComponent.fromLegacyText(message);
    for (var part : parts) {
      part.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url));
    }
    player.spigot().sendMessage(parts);
  }

  void status(Player player) {
    var accounts = ledger.eligible(player.getUniqueId());
    if (accounts.isEmpty()) {
      send(player, "empty", Map.of("command", "/stream setup"));
    }
    for (var account : accounts) {
      send(
          player,
          account.owner().equals(player.getUniqueId()) ? "owned" : "shared",
          Map.of(
              "provider",
              account.id().providerId().displayName(),
              "account",
              account.displayName()));
    }
  }

  void unlink(Player player, StreamProviderId provider) {
    String command = "/stream unlink " + provider.value();
    if (sessions.current(player.getUniqueId()).isEmpty()) {
      send(player, "login", Map.of("command", command));
      return;
    }
    unlink(player, player.getUniqueId(), provider, command);
  }

  private void unlink(
      CommandSender sender, UUID target, StreamProviderId provider, String command) {
    var result = ledger.unlink(target, provider);
    send(
        sender,
        switch (result) {
          case SUCCESS -> "unlinked";
          case NOT_FOUND -> "missing";
          default -> "not-saved";
        },
        Map.of("provider", provider.displayName(), "command", command));
  }

  void admin(CommandSender sender, String[] args) {
    boolean share = "share".equalsIgnoreCase(args[0]);
    if (share
        ? args.length != 5
            || (!"add".equalsIgnoreCase(args[1]) && !"remove".equalsIgnoreCase(args[1]))
        : args.length != 3) {
      usage(sender, true);
      return;
    }
    var provider = StreamProviderId.parse(args[2]).orElse(null);
    if (provider == null || !PROVIDERS.contains(provider.value())) {
      usage(sender, true);
      return;
    }
    UUID owner = resolve(sender, args[share ? 3 : 1]);
    UUID target = share ? resolve(sender, args[4]) : owner;
    String command = "/streamguard " + String.join(" ", args);
    if (owner == null || target == null) {
      send(sender, "unknown", Map.of("command", command));
      return;
    }
    if (!share) {
      unlink(sender, owner, provider, command);
      return;
    }
    boolean add = "add".equalsIgnoreCase(args[1]);
    UUID operator = sender instanceof Player p ? p.getUniqueId() : null;
    VerifiedAccount account;
    VerifiedAccountLedger.Result result;
    // Keep ownership lookup and grant atomic with respect to a concurrent OAuth replacement.
    synchronized (ledger) {
      account =
          ledger.eligible(owner).stream()
              .filter(a -> a.owner().equals(owner) && a.id().providerId().equals(provider))
              .findFirst()
              .orElse(null);
      if (account == null) {
        result = VerifiedAccountLedger.Result.NOT_FOUND;
      } else {
        result =
            add
                ? ledger.grant(account.id(), target, operator)
                : ledger.removeGrant(account.id(), target, operator);
      }
    }
    if (account == null) {
      send(sender, "unverified", Map.of("command", command, "provider", provider.displayName()));
      return;
    }
    send(
        sender,
        switch (result) {
          case SUCCESS -> add ? "added" : "removed";
          case NOT_FOUND -> "no-share";
          default -> "not-saved";
        },
        Map.of("command", command, "player", args[4], "account", account.displayName()));
  }

  private static UUID resolve(CommandSender sender, String value) {
    try {
      UUID id = UUID.fromString(value);
      if (id.toString().equalsIgnoreCase(value)) {
        return id;
      }
    } catch (IllegalArgumentException ignored) {
      // Names must match a real player, never a synthesized offline UUID.
    }
    var online = sender.getServer().getPlayerExact(value);
    if (online != null) {
      return online.getUniqueId();
    }
    var known = sender.getServer().getOfflinePlayerIfCached(value);
    return known != null && known.hasPlayedBefore() ? known.getUniqueId() : null;
  }

  public static OAuthLinking.Listener notifications(
      MessageService messages,
      Consumer<Runnable> main,
      Function<UUID, Player> online,
      Consumer<Player> verify) {
    return (id, result) -> {
      try {
        main.accept(
            () -> {
              Player player = online.apply(id);
              if (player == null || !player.isOnline()) {
                return;
              }
              player.sendMessage(
                  messages.chatResult(
                      result.locale(),
                      result.outcome(),
                      Map.of(
                          "provider",
                          result.provider().displayName(),
                          "account",
                          result.account())));
              if (result.outcome() == OAuthLinking.Outcome.LINKED) {
                verify.accept(player);
              }
            });
      } catch (IllegalPluginAccessException stopping) {
        // The scheduler no longer accepts tasks during disable.
      }
    };
  }
}
