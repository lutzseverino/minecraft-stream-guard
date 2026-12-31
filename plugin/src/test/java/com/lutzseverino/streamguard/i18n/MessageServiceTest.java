package com.lutzseverino.streamguard.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.application.OAuthLinking.Outcome;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class MessageServiceTest {

  @Test
  void rendersPlaceholderValuesAsTextInsteadOfMiniMessageMarkup() {
    MessageService messages = new MessageService(Map.of(), "en_US", "en_US");

    String rendered =
        PlainTextComponentSerializer.plainText()
            .serialize(
                messages.renderTemplate(
                    "<green>Channel: {channel}</green>",
                    Map.of("channel", "<red>not formatting</red>")));

    assertEquals("Channel: <red>not formatting</red>", rendered);
  }

  @Test
  void localizedLinkTextFallsBackWithinLanguage(@TempDir Path lang) throws Exception {
    Files.writeString(lang.resolve("es_ES.yml"), "stream:\n  link:\n    saved: anterior\n");
    Files.writeString(lang.resolve("en_US.yml"), "stream:\n  link:\n    saved: old\n");
    Files.writeString(lang.resolve("ca_ES.yml"), "stream:\n  link:\n    taken: custom\n");
    var messages = new MessageService(lang.toFile(), "es_ES", "en_US");
    assertEquals("ca_ES", messages.clientLocale("val_ES"));
    assertEquals("ca_ES", messages.clientLocale("ca-AD"));
    assertEquals("en_US", messages.clientLocale("en_GB"));
    assertEquals("es_ES", messages.clientLocale("es_MX"));
    assertEquals("es_ES", messages.clientLocale("fr_FR"));
    assertEquals(
        "anterior", messages.legacy(messages.clientLocale(""), "stream.link.saved", Map.of()));
    assertEquals("custom", messages.legacy("ca_ES", "stream.link.taken", Map.of()));
    assertTrue(
        messages
            .chatResult("ca_ES", Outcome.INVALID, Map.of("provider", "Twitch"))
            .contains("L'enllaç ha caducat. Escriu"));
    assertTrue(
        messages
            .chatResult(
                "en_US",
                Outcome.LINKED,
                Map.of("provider", "YouTube", "account", "<red>Title</red>"))
            .contains("<red>Title</red>"));
    assertTrue(
        messages
            .legacy(messages.clientLocale(""), "stream.link.start", Map.of())
            .contains("Abre este enlace"));
    for (var language : List.of("ca_ES", "es_ES", "en_US")) {
      for (var result : Outcome.values()) {
        if (result != Outcome.LINKED)
          assertTrue(
              messages
                  .chatResult(language, result, Map.of("provider", "YouTube"))
                  .contains("/stream link youtube"));
      }
    }
  }

  @Test
  void accountTitlesCannotSupplyLegacyColorsOrMorePlaceholders(@TempDir Path lang) {
    var messages = new MessageService(lang.toFile(), "en_US", "en_US");
    var fields = Map.of("provider", "Twitch", "account", "§a{provider}<red>");
    String chat = messages.chatResult("en_US", Outcome.LINKED, fields);
    assertTrue(chat.contains("{provider}<red>"), chat);
    assertTrue(!chat.contains("§a{provider}"), chat);
  }

  @Test
  void entryAndBlockedActionsNameTheNextCommandInEveryLanguage() {
    for (String locale : List.of("es_ES", "ca_ES", "en_US")) {
      var catalog = MessageService.bundled(locale);
      for (String action : List.of("join", "interaction", "movement", "chat", "command")) {
        assertTrue(catalog.get("stream.locked.unlinked." + action).contains("/stream setup"));
        assertTrue(catalog.get("stream.locked.not-live." + action).contains("/stream verify"));
      }
    }
  }

  @Test
  void spanishMessagesUseAccents() {
    var spanish = String.join(" ", MessageService.bundled("es_ES").values());
    var missingAccent =
        Pattern.compile(
            "\\b(vinculacion|esta (configurado|desactivada|activo|vinculada)|estan|todavia|despues|vacio|comprobacion|aun|duracion|verificacion)\\b",
            Pattern.CASE_INSENSITIVE);
    assertEquals(List.of(), missingAccent.matcher(spanish).results().map(r -> r.group()).toList());
  }

  @Test
  void allCatalogsHaveMatchingKeysAndPlaceholders() {
    var ca = keys("ca_ES");
    assertTrue(ca.containsKey("stream.link.start"));
    assertEquals(ca, keys("en_US"));
    assertEquals(ca, keys("es_ES"));
  }

  private Map<String, List<String>> keys(String locale) {
    var keys = new TreeMap<String, List<String>>();
    var variable = Pattern.compile("\\{\\w+\\}");
    MessageService.bundled(locale)
        .forEach(
            (key, value) -> {
              keys.put(
                  key, variable.matcher(value).results().map(r -> r.group()).sorted().toList());
            });
    return keys;
  }
}
