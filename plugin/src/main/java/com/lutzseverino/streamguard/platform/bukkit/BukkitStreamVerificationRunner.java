package com.lutzseverino.streamguard.platform.bukkit;

import com.lutzseverino.streamguard.application.StreamService;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.domain.VerificationStatus;
import java.util.Map;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class BukkitStreamVerificationRunner {

  private final JavaPlugin plugin;
  private final StreamService streamService;
  private final BukkitMessages messages;

  public BukkitStreamVerificationRunner(
      JavaPlugin plugin, StreamService streamService, BukkitMessages messages) {
    this.plugin = plugin;
    this.streamService = streamService;
    this.messages = messages;
  }

  public void verify(Player player) {
    UUID playerId = player.getUniqueId();
    String playerName = player.getName();
    if (streamService.status(playerId, playerName).streamLinkOptional().isEmpty()) {
      messages.send(player, "stream.unlinked", Map.of());
      return;
    }
    messages.send(player, "stream.verify.started", Map.of());
    plugin
        .getServer()
        .getScheduler()
        .runTaskAsynchronously(
            plugin,
            () -> {
              VerificationStatus status = streamService.verify(playerId, playerName);
              plugin
                  .getServer()
                  .getScheduler()
                  .runTask(
                      plugin,
                      () -> {
                        Player online = plugin.getServer().getPlayer(playerId);
                        if (online != null && online.isOnline()) {
                          sendVerification(online, status);
                        }
                      });
            });
  }

  public void sendVerification(Player player, VerificationStatus status) {
    if (status.live()) {
      messages.send(
          player,
          "stream.live",
          Map.of(
              "platform",
              status
                  .verifiedProviderId()
                  .map(StreamProviderId::displayName)
                  .orElseGet(() -> messages.template(player, "stream.state.unknown"))));
      return;
    }
    // Installed catalogs may still use {detail}. Provider diagnostics are not localized.
    messages.send(
        player,
        "stream.not-live",
        Map.of("detail", messages.template(player, "stream.state.not-live")));
  }
}
