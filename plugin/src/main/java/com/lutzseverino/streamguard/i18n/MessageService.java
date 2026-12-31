package com.lutzseverino.streamguard.i18n;

import com.lutzseverino.streamguard.application.OAuthLinking.Outcome;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

public final class MessageService {

  private final MiniMessage miniMessage = MiniMessage.miniMessage();
  private final LegacyComponentSerializer legacyText = LegacyComponentSerializer.legacySection();
  private final PlainTextComponentSerializer plainText = PlainTextComponentSerializer.plainText();
  private final Map<String, Map<String, String>> bundles;
  private final String defaultLocale;
  private final String fallbackLocale;

  public MessageService(File langDirectory, String defaultLocale, String fallbackLocale) {
    this(
        Map.of(
            "en_US",
            load(langDirectory, "en_US"),
            "ca_ES",
            load(langDirectory, "ca_ES"),
            "es_ES",
            load(langDirectory, "es_ES")),
        defaultLocale,
        fallbackLocale);
  }

  MessageService(
      Map<String, Map<String, String>> bundles, String defaultLocale, String fallbackLocale) {
    this.defaultLocale = normalize(defaultLocale);
    this.fallbackLocale = normalize(fallbackLocale);
    this.bundles = Map.copyOf(bundles);
  }

  public Component render(String locale, String key, Map<String, String> placeholders) {
    String template = lookup(normalize(locale), key);
    return renderTemplate(template, placeholders);
  }

  public String defaultTemplate(String key) {
    return lookup(defaultLocale, key);
  }

  public Component renderDefault(String key, Map<String, String> placeholders) {
    return render(defaultLocale, key, placeholders);
  }

  public String renderPlainDefault(String key, Map<String, String> placeholders) {
    return plainText.serialize(renderDefault(key, placeholders));
  }

  public String renderLegacyDefault(String key, Map<String, String> placeholders) {
    return legacyText.serialize(renderDefault(key, placeholders));
  }

  public String renderLegacyTemplate(String template, Map<String, String> placeholders) {
    return legacyText.serialize(renderTemplate(template, placeholders));
  }

  public Component renderTemplate(String template, Map<String, String> placeholders) {
    String rendered = template == null ? "" : template;
    for (Map.Entry<String, String> entry : placeholders.entrySet()) {
      if (!entry.getKey().equals("account")) {
        rendered = replacePlaceholder(rendered, entry);
      }
    }
    // A provider title can contain placeholder syntax as well as MiniMessage tags.
    String title = placeholders.get("account");
    if (title != null) {
      return miniMessage.deserialize(
          rendered.replace("{account}", "<account>"),
          Placeholder.unparsed("account", title.replace("§", "")));
    }
    return miniMessage.deserialize(rendered);
  }

  private static Map<String, String> load(File directory, String locale) {
    var strings = new HashMap<>(bundled(locale));
    File file = new File(directory, locale + ".yml");
    if (file.isFile()) {
      try (var in = Files.newInputStream(file.toPath())) {
        strings.putAll(read(in));
      } catch (IOException | RuntimeException failure) {
        Logger.getLogger(MessageService.class.getName())
            .warning("Could not read " + locale + " messages. Using bundled text.");
      }
    }
    return Map.copyOf(strings);
  }

  static Map<String, String> bundled(String locale) {
    try (var in = MessageService.class.getResourceAsStream("/lang/" + locale + ".yml")) {
      return read(in);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Map<String, String> read(InputStream input) {
    Map<String, String> strings = new HashMap<>();
    flatten("", new Yaml(new SafeConstructor(new LoaderOptions())).load(input), strings);
    return strings;
  }

  private static void flatten(String prefix, Object value, Map<String, String> strings) {
    if (value instanceof Map<?, ?> section) {
      section.forEach((key, child) -> flatten(prefix + key + ".", child, strings));
    } else if (value instanceof String text && !prefix.isEmpty()) {
      strings.put(prefix.substring(0, prefix.length() - 1), text);
    }
  }

  private String lookup(String locale, String key) {
    for (String language : List.of(locale, fallbackLocale, "en_US")) {
      String template = bundles.getOrDefault(language, Map.of()).get(key);
      if (template != null) {
        return template;
      }
    }
    return "<red>" + key + "</red>";
  }

  public String linkLocale(String client) {
    String language = client.toLowerCase(Locale.ROOT);
    if (language.startsWith("es")) {
      return "es_ES";
    }
    if (language.startsWith("ca") || language.startsWith("val")) {
      return "ca_ES";
    }
    if (language.startsWith("en")) {
      return "en_US";
    }
    return defaultLocale;
  }

  public String legacy(String locale, String key, Map<String, String> values) {
    return legacyText.serialize(render(locale, key, values));
  }

  public String page(String locale, String key, Map<String, String> values) {
    // Web copy is plain text. Insert the player last so names stay literal.
    return lookup(normalize(locale), "web." + key)
        .replace("{provider}", values.getOrDefault("provider", ""))
        .replace("{player}", values.getOrDefault("player", ""));
  }

  public String chatResult(String locale, Outcome outcome, Map<String, String> values) {
    String key =
        switch (outcome) {
          case LINKED -> "verified";
          case INVALID -> "expired";
          case TAKEN -> "taken";
          case CANCELLED -> "cancelled";
          case NO_CHANNEL -> "no-channel";
          case PROVIDER_FAILURE -> "provider-failure";
          case FAILED -> "not-saved";
        };
    var fields = new HashMap<>(values);
    fields.put("command", "/stream link " + values.get("provider").toLowerCase(Locale.ROOT));
    var message = render(locale, "stream.link." + key, fields);
    if (outcome == Outcome.TAKEN) {
      message =
          message.append(Component.space()).append(render(locale, "stream.link.retry", fields));
    }
    return legacyText.serialize(message);
  }

  private String replacePlaceholder(String template, Map.Entry<String, String> placeholder) {
    String key = Objects.requireNonNull(placeholder.getKey(), "placeholder key");
    String value = Objects.requireNonNull(placeholder.getValue(), "placeholder value");
    return template.replace("{" + key + "}", miniMessage.escapeTags(value.replace("§", "")));
  }

  private static String normalize(String locale) {
    if (locale == null || locale.isBlank()) {
      return Locale.US.toString();
    }
    return locale.replace('-', '_');
  }
}
