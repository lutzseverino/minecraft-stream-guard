package com.lutzseverino.streamguard.platform.bukkit;

import com.lutzseverino.streamguard.i18n.MessageService;
import java.util.Map;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Read the recipient's current language, including for replies delivered later. */
public record BukkitMessages(MessageService catalog) {
  String locale(CommandSender recipient) {
    return catalog.clientLocale(
        recipient instanceof Player player ? player.locale().toString() : "");
  }

  String template(CommandSender recipient, String key) {
    return catalog.template(locale(recipient), key);
  }

  String render(CommandSender recipient, String key, Map<String, String> fields) {
    return catalog.legacy(locale(recipient), key, fields);
  }

  void send(CommandSender recipient, String key, Map<String, String> fields) {
    recipient.sendMessage(render(recipient, key, fields));
  }
}
