package com.lutzseverino.streamguard.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.config.SettingsReader;
import com.lutzseverino.streamguard.config.StreamGuardSettings;
import com.lutzseverino.streamguard.config.StreamGuardSettings.OAuth;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.Yaml;

final class OAuthConfigurationTest {
  private static final String ORIGIN = "https://stream.example.test";
  private static final String COOKIE = "__Host-example-oauth";
  @TempDir Path temp;

  @Test
  void packagedAndMissingConfigurationLeaveOAuthDisabled() throws Exception {
    assertEquals(new OAuth(false, "", "", ""), load(Map.of()));
    try (var stream = getClass().getResourceAsStream("/config.yml")) {
      Map<String, Object> config = new Yaml().load(stream);
      assertEquals(
          Map.of("enabled", false, "origin", "", "cookie-name", "", "enrollment-file", ""),
          config.get("oauth"));
    }
    assertEquals(
        new OAuth(true, ORIGIN, COOKIE, "file"),
        load(
            Map.of(
                "oauth.enabled",
                "true",
                "oauth.origin",
                ORIGIN,
                "oauth.cookie-name",
                COOKIE,
                "oauth.enrollment-file",
                "file")));
  }

  private static OAuth load(Map<String, String> values) {
    return StreamGuardSettings.load(
            new SettingsReader() {
              public String string(String path, String fallback) {
                return values.getOrDefault(path, fallback);
              }

              public boolean bool(String path, boolean fallback) {
                return Boolean.parseBoolean(string(path, Boolean.toString(fallback)));
              }

              public int integer(String path, int fallback) {
                return fallback;
              }

              public List<String> stringList(String path) {
                return List.of();
              }

              public Set<String> keys(String path) {
                return Set.of();
              }
            })
        .oauth();
  }

  @Test
  void rejectsInvalidFieldsWithoutEchoingInput() {
    for (String origin :
        new String[] {
          "",
          "http://secret",
          "https://secret/",
          "https://secret:99999",
          "https://secret@",
          "https://secret@host",
          "https://host?secret",
          "https://host#secret",
          "bad secret"
        }) {
      assertEquals(
          "Invalid oauth.origin",
          assertThrows(
                  IllegalArgumentException.class, () -> new OAuth(true, origin, COOKIE, "file"))
              .getMessage());
    }
    for (String cookie :
        new String[] {"", "secret", "__Host-", "__Host-secret;bad", "__Host-a\r\nsecret"}) {
      assertEquals(
          "Invalid oauth.cookie-name",
          assertThrows(
                  IllegalArgumentException.class, () -> new OAuth(true, ORIGIN, cookie, "file"))
              .getMessage());
    }
    assertThrows(IllegalArgumentException.class, () -> new OAuth(true, ORIGIN, COOKIE, ""));
  }

  @Test
  void onlyExplicitValidExternalEnrollmentsAreAvailable() throws Exception {
    Path plugin = Files.createDirectory(temp.resolve("plugin"));
    Path file = temp.resolve("private.json");
    Logger log = Logger.getAnonymousLogger();
    OAuth settings = new OAuth(true, ORIGIN, COOKIE, file.toString());
    assertTrue(OAuthProviders.load(new OAuth(false, "", "", ""), plugin, log).isEmpty());
    assertInvalid(settings, plugin);
    String valid =
        """
        {"twitch":{"clientId":"id","clientSecret":"super-secret","redirectUri":"https://stream.example.test/oauth/twitch/callback"}}
        """;
    for (String body :
        new String[] {
          "{super-secret",
          "null",
          "[]",
          "{\"twitch\":null}",
          valid + "{}",
          valid.replace("\"id\"", "12"),
          valid.replace("super-secret", " "),
          valid.replace("\"clientId\"", "\"clientId\":\"dup\",\"clientId\"")
        }) {
      Files.writeString(file, body);
      assertInvalid(settings, plugin);
    }
    Files.writeString(file, valid.replace("twitch/callback", "youtube/callback"));
    assertEquals(
        "Invalid oauth.enrollment-file twitch.redirectUri",
        assertThrows(
                IllegalArgumentException.class, () -> OAuthProviders.load(settings, plugin, log))
            .getMessage());
    Files.writeString(file, valid);
    var providers = OAuthProviders.load(settings, plugin, log);
    assertEquals(Set.of(StreamProviderId.TWITCH), providers.keySet());
    assertFalse(providers.toString().contains("super-secret"));
    Path internal = Files.writeString(plugin.resolve("private.json"), valid);
    assertInvalid(new OAuth(true, ORIGIN, COOKIE, internal.toString()), plugin);
    Files.createFile(Files.createDirectory(temp.resolve(".git")).resolve("HEAD"));
    assertInvalid(settings, plugin);
  }

  private static void assertInvalid(OAuth settings, Path plugin) {
    var error =
        assertThrows(
            IllegalArgumentException.class,
            () -> OAuthProviders.load(settings, plugin, Logger.getAnonymousLogger()));
    assertTrue(error.getMessage().startsWith("Invalid oauth.enrollment-file"));
    assertFalse(error.getMessage().contains("secret"));
    assertFalse(error.getMessage().contains(settings.enrollmentFile()));
    assertNull(error.getCause());
  }
}
