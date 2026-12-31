package com.lutzseverino.streamguard.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.i18n.MessageService;
import com.lutzseverino.streamguard.platform.bukkit.BukkitSettingsReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class StreamGuardSettingsTest {

  @Test
  void firstTimeGraceAcceptsCustomSecondsAndClampsNegativeValues() {
    var config = new YamlConfiguration();
    var reader = new BukkitSettingsReader(config);
    config.set("enforcement.first-time-grace-seconds", 720);
    assertEquals(720, StreamGuardSettings.load(reader).enforcement().firstTimeGrace().toSeconds());
    config.set("enforcement.first-time-grace-seconds", -1);
    assertEquals(0, StreamGuardSettings.load(reader).enforcement().firstTimeGrace().toSeconds());
  }

  @Test
  void loadsArbitraryProviderOptionsWithoutTypedProviderRecords() {
    MapSettingsReader reader =
        new MapSettingsReader(
            Map.of(
                "providers.discord.enabled", "true",
                "providers.discord.guild-id", "123",
                "providers.discord.activity-name", "Minecraft",
                "providers.twitch.enabled", "false",
                "providers.twitch.client-id", "abc"));

    StreamGuardSettings settings = StreamGuardSettings.load(reader);

    StreamGuardSettings.ProviderSettings discord =
        settings.providers().get(new StreamProviderId("discord"));
    assertTrue(discord.enabled());
    assertEquals("123", discord.option("guild-id"));
    assertEquals("Minecraft", discord.option("activity-name"));
    assertFalse(settings.providers().get(StreamProviderId.TWITCH).enabled());
    assertEquals("abc", settings.providers().get(StreamProviderId.TWITCH).option("client-id"));
  }

  @Test
  void shippedPickerFollowsClientLanguageUnlessTextIsConfigured(@TempDir Path lang)
      throws Exception {
    var config = new YamlConfiguration();
    try (var input = getClass().getResourceAsStream("/config.yml")) {
      config.load(new InputStreamReader(input, StandardCharsets.UTF_8));
    }
    assertTrue(picker(config, lang, "fr-FR", false).title().contains("Choose"));
    var spanish = picker(config, lang, "es-ES", false);
    assertTrue(spanish.title().contains("Elige"));
    assertTrue(spanish.cancel().name().contains("Cancelar"));
    assertTrue(spanish.cancel().lore().get(0).contains("Cerrar"));
    var twitch = spanish.providers().get(0);
    assertTrue(twitch.item().name().contains("Twitch"));
    assertTrue(twitch.item().lore().get(0).contains("Haz clic"));
    assertTrue(twitch.item().lore().get(1).contains("Ejemplo"));
    assertEquals("nombre de usuario", twitch.inputHint());
    assertTrue(spanish.providers().get(1).inputHint().contains("identificador"));
    assertTrue(
        picker(config, lang, "es-MX", true)
            .providers()
            .get(0)
            .item()
            .lore()
            .get(0)
            .contains("verificar"));
    assertTrue(picker(config, lang, "en-GB", false).title().contains("Choose"));
    var catalan = picker(config, lang, "ca-ES", false);
    assertTrue(catalan.title().contains("Tria"));
    assertTrue(catalan.cancel().name().contains("Cancel·la"));
    assertTrue(catalan.providers().get(0).item().lore().get(0).contains("Fes clic"));
    assertEquals("el teu nom d’usuari", catalan.providers().get(0).inputHint());

    String path = "onboarding.provider-picker.";
    config.set(path + "title", "<gold>Pick</gold>");
    config.set(path + "cancel.name", "Back");
    config.set(path + "cancel.lore", List.of());
    config.set(path + "providers.twitch.name", "Custom");
    config.set(path + "providers.twitch.lore", List.of("First", "Second"));
    config.set(path + "providers.twitch.input-hint", "Login");
    for (boolean ownership : List.of(false, true)) {
      var custom = picker(config, lang, "ca-ES", ownership);
      assertEquals("<gold>Pick</gold>", custom.title());
      assertEquals("Back", custom.cancel().name());
      assertTrue(custom.cancel().lore().isEmpty());
      var button = custom.providers().get(0);
      assertEquals("Custom", button.item().name());
      assertEquals(List.of("First", "Second"), button.item().lore());
      assertEquals("Login", button.inputHint());
    }
  }

  private StreamGuardSettings.ProviderPicker picker(
      YamlConfiguration config, Path lang, String client, boolean ownership) {
    var settings = StreamGuardSettings.load(new BukkitSettingsReader(config));
    var messages = new MessageService(lang.toFile(), settings.language().defaultLocale(), "en_US");
    return settings
        .onboarding()
        .providerPicker()
        .withDefaults(key -> messages.template(messages.clientLocale(client), key), ownership);
  }

  @Test
  void loadsConfigurableOnboardingProviderButtons() {
    MapSettingsReader reader =
        new MapSettingsReader(
            Map.ofEntries(
                Map.entry("onboarding.enabled", "true"),
                Map.entry("onboarding.provider-picker.title", "<gold>Pick</gold>"),
                Map.entry("onboarding.provider-picker.rows", "4"),
                Map.entry("onboarding.provider-picker.providers.twitch.enabled", "true"),
                Map.entry("onboarding.provider-picker.providers.twitch.slot", "13"),
                Map.entry("onboarding.provider-picker.providers.twitch.material", "PURPLE_WOOL"),
                Map.entry(
                    "onboarding.provider-picker.providers.twitch.name",
                    "<light_purple>Twitch</light_purple>"),
                Map.entry("onboarding.provider-picker.providers.twitch.input-hint", "Twitch name"),
                Map.entry("onboarding.chat-input.timeout-seconds", "90"),
                Map.entry("onboarding.chat-input.max-length", "80"),
                Map.entry("onboarding.chat-input.cancel-keyword", "stop"),
                Map.entry("onboarding.chat-input.verify-after-link", "false")));

    StreamGuardSettings settings = StreamGuardSettings.load(reader);

    assertTrue(settings.onboarding().enabled());
    assertEquals("<gold>Pick</gold>", settings.onboarding().providerPicker().title());
    assertEquals(4, settings.onboarding().providerPicker().rows());
    assertEquals(1, settings.onboarding().providerPicker().providers().size());
    StreamGuardSettings.ProviderButton button =
        settings.onboarding().providerPicker().providers().get(0);
    assertEquals(StreamProviderId.TWITCH, button.providerId());
    assertEquals(13, button.slot());
    assertEquals("PURPLE_WOOL", button.item().material());
    assertEquals("Twitch name", button.inputHint());
    assertEquals(90, settings.onboarding().chatInput().timeoutSeconds());
    assertEquals(80, settings.onboarding().chatInput().maxLength());
    assertEquals("stop", settings.onboarding().chatInput().cancelKeyword());
    assertFalse(settings.onboarding().chatInput().verifyAfterLink());
  }

  @Test
  void loadsLiveFeedWebSettings() {
    MapSettingsReader reader =
        new MapSettingsReader(
            Map.of(
                "web.live-feed.enabled", "true",
                "web.live-feed.bind-host", "0.0.0.0",
                "web.live-feed.port", "9000",
                "web.live-feed.path", "streams/live",
                "web.live-feed.update-interval-seconds", "20",
                "web.live-feed.metadata-cache-seconds", "120"));

    StreamGuardSettings settings = StreamGuardSettings.load(reader);

    assertTrue(settings.web().liveFeed().enabled());
    assertEquals("0.0.0.0", settings.web().liveFeed().bindHost());
    assertEquals(9000, settings.web().liveFeed().port());
    assertEquals("/streams/live", settings.web().liveFeed().path());
    assertEquals(20, settings.web().liveFeed().updateIntervalSeconds());
    assertEquals(120, settings.web().liveFeed().metadataCacheSeconds());
  }

  @Test
  void loadsVerificationCacheSettings() {
    MapSettingsReader reader =
        new MapSettingsReader(
            Map.of(
                "verification.cache.live-seconds", "45",
                "verification.cache.offline-seconds", "180",
                "verification.maximum-status-age-seconds", "240"));

    StreamGuardSettings settings = StreamGuardSettings.load(reader);

    assertEquals(45, settings.verification().cache().liveTimeToLive().toSeconds());
    assertEquals(180, settings.verification().cache().offlineTimeToLive().toSeconds());
    assertEquals(240, settings.verification().maximumStatusAge().toSeconds());
  }

  private static final class MapSettingsReader implements SettingsReader {

    private final Map<String, String> values;

    private MapSettingsReader(Map<String, String> values) {
      this.values = new HashMap<>(values);
    }

    @Override
    public String string(String path, String fallback) {
      return values.getOrDefault(path, fallback);
    }

    @Override
    public boolean bool(String path, boolean fallback) {
      return values.containsKey(path) ? Boolean.parseBoolean(values.get(path)) : fallback;
    }

    @Override
    public int integer(String path, int fallback) {
      if (!values.containsKey(path)) {
        return fallback;
      }
      return Integer.parseInt(values.get(path));
    }

    @Override
    public List<String> stringList(String path) {
      return List.of();
    }

    @Override
    public Set<String> keys(String path) {
      String prefix = path + ".";
      return values.keySet().stream()
          .filter(key -> key.startsWith(prefix))
          .map(key -> key.substring(prefix.length()))
          .map(key -> key.split("\\.", 2)[0])
          .collect(Collectors.toCollection(() -> new java.util.TreeSet<>()));
    }
  }
}
