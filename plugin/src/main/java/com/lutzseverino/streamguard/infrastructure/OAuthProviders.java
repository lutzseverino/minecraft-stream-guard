package com.lutzseverino.streamguard.infrastructure;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.lutzseverino.streamguard.application.OAuthProvider;
import com.lutzseverino.streamguard.config.StreamGuardSettings.OAuth;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

public final class OAuthProviders {
  private OAuthProviders() {}

  record Enrollment(String clientId, String clientSecret, String redirectUri) {
    @Override
    public String toString() {
      return "OAuth enrollment [redacted]";
    }
  }

  public static Map<StreamProviderId, OAuthProvider> load(
      OAuth settings, Path pluginFolder, Logger logger) {
    if (!settings.enabled()) {
      return Map.of();
    }
    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    return load(
        settings,
        pluginFolder,
        logger,
        request ->
            client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)));
  }

  static Map<StreamProviderId, OAuthProvider> load(
      OAuth settings, Path pluginFolder, Logger logger, OAuthClient.Transport transport) {
    if (!settings.enabled()) {
      return Map.of();
    }
    Map<StreamProviderId, Enrollment> enrollments;
    try {
      Path file = Path.of(settings.enrollmentFile()).toRealPath();
      if (!Files.isRegularFile(file) || file.startsWith(pluginFolder.toRealPath())) {
        throw invalid();
      }
      for (Path dir = file.getParent(); dir != null; dir = dir.getParent()) {
        if (Files.isRegularFile(dir.resolve(".git")) || Files.exists(dir.resolve(".git/HEAD"))) {
          throw invalid();
        }
      }
      try (JsonReader reader = new JsonReader(Files.newBufferedReader(file))) {
        reader.setStrictness(Strictness.STRICT);
        enrollments = read(reader);
      }
    } catch (IOException | RuntimeException failure) {
      throw invalid();
    }
    Map<StreamProviderId, OAuthProvider> providers = new HashMap<>();
    enrollments.forEach(
        (id, enrollment) -> {
          String expected = settings.origin() + "/oauth/" + id.value() + "/callback";
          if (!expected.equals(enrollment.redirectUri())) {
            throw new IllegalArgumentException(
                "Invalid oauth.enrollment-file " + id.value() + ".redirectUri");
          }
          providers.put(id, new OAuthClient(id, enrollment, logger, transport));
        });
    return Map.copyOf(providers);
  }

  private static Map<StreamProviderId, Enrollment> read(JsonReader reader) throws IOException {
    Map<StreamProviderId, Enrollment> entries = new HashMap<>();
    reader.beginObject();
    while (reader.hasNext()) {
      StreamProviderId id =
          switch (reader.nextName()) {
            case "twitch" -> StreamProviderId.TWITCH;
            case "youtube" -> StreamProviderId.YOUTUBE;
            default -> throw invalid();
          };
      if (entries.containsKey(id)) {
        throw invalid();
      }
      Map<String, String> fields = new HashMap<>();
      reader.beginObject();
      while (reader.hasNext()) {
        String key = reader.nextName();
        if (reader.peek() != JsonToken.STRING || fields.containsKey(key)) {
          throw invalid();
        }
        String value = reader.nextString();
        if (value.isBlank()) {
          throw invalid();
        }
        fields.put(key, value);
      }
      reader.endObject();
      if (!fields.keySet().equals(Set.of("clientId", "clientSecret", "redirectUri"))) {
        throw invalid();
      }
      entries.put(
          id,
          new Enrollment(
              fields.get("clientId"), fields.get("clientSecret"), fields.get("redirectUri")));
    }
    reader.endObject();
    if (reader.peek() != JsonToken.END_DOCUMENT) {
      throw invalid();
    }
    return entries;
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid oauth.enrollment-file");
  }
}
