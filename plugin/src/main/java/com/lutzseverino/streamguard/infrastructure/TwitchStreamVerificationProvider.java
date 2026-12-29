package com.lutzseverino.streamguard.infrastructure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lutzseverino.streamguard.application.LiveStreamMetadata;
import com.lutzseverino.streamguard.application.StreamMetadataProvider;
import com.lutzseverino.streamguard.application.StreamVerificationProvider;
import com.lutzseverino.streamguard.application.VerificationResult;
import com.lutzseverino.streamguard.domain.StreamLink;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Level;
import java.util.logging.Logger;

@SuppressWarnings("UastIncorrectHttpHeaderInspection")
public final class TwitchStreamVerificationProvider
    implements StreamVerificationProvider, StreamMetadataProvider {

  private static final URI TOKEN_URI = URI.create("https://id.twitch.tv/oauth2/token");
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
  private static final int MAX_STREAMS_PER_REQUEST = 100;

  private final boolean enabled;
  private final String clientId;
  private final String clientSecret;
  private final Transport transport;
  private final Logger logger;
  private String accessToken = "";
  private Instant tokenExpiresAt = Instant.EPOCH;

  public TwitchStreamVerificationProvider(boolean enabled, String clientId, String clientSecret) {
    this(
        enabled,
        clientId,
        clientSecret,
        Logger.getLogger(TwitchStreamVerificationProvider.class.getName()));
  }

  public TwitchStreamVerificationProvider(
      boolean enabled, String clientId, String clientSecret, Logger logger) {
    this(enabled, clientId, clientSecret, logger, httpTransport());
  }

  @FunctionalInterface
  interface Transport {
    String send(HttpRequest request) throws IOException, InterruptedException;
  }

  private static Transport httpTransport() {
    HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    return request -> {
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() < 200 || response.statusCode() >= 300) {
        String operation = TOKEN_URI.equals(request.uri()) ? "token request" : "Twitch";
        throw new IOException(operation + " returned HTTP " + response.statusCode());
      }
      return response.body();
    };
  }

  TwitchStreamVerificationProvider(
      boolean enabled, String clientId, String clientSecret, Logger logger, Transport transport) {
    this.enabled = enabled;
    this.clientId = clientId == null ? "" : clientId;
    this.clientSecret = clientSecret == null ? "" : clientSecret;
    this.transport = transport;
    this.logger = logger;
  }

  @Override
  public VerificationResult verify(StreamLink link) {
    return verifyAll(List.of(link)).get(link);
  }

  @Override
  public Map<StreamLink, VerificationResult> verifyAll(Collection<StreamLink> links) {
    if (!enabled) {
      return offlineResults(links, "Twitch verification is disabled.");
    }
    if (clientId.isBlank() || clientSecret.isBlank()) {
      return offlineResults(links, "Twitch credentials are missing.");
    }
    try {
      Map<StreamLink, JsonObject> streams = liveStreams(links);
      Map<StreamLink, VerificationResult> results = new LinkedHashMap<>();
      for (StreamLink link : links) {
        results.put(
            link,
            streams.containsKey(normalized(link))
                ? VerificationResult.live(link.providerId(), "Twitch channel is live.")
                : VerificationResult.offline(link.providerId(), "Twitch channel is not live."));
      }
      return Map.copyOf(results);
    } catch (IOException exception) {
      return unavailableResults(links, "Twitch verification failed: " + exception.getMessage());
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      return unavailableResults(links, "Twitch verification was interrupted.");
    } catch (RuntimeException exception) {
      return unavailableResults(links, "Twitch response could not be read.");
    }
  }

  @Override
  public Optional<LiveStreamMetadata> metadata(StreamLink link) {
    if (!enabled || clientId.isBlank() || clientSecret.isBlank()) {
      return Optional.empty();
    }
    try {
      return Optional.ofNullable(liveStreams(List.of(link)).get(normalized(link)))
          .filter(stream -> !link.byId() || string(stream, "user_login").isPresent())
          .map(stream -> metadataFromStream(link, stream));
    } catch (IOException | RuntimeException exception) {
      logger.log(
          Level.WARNING, "Twitch metadata lookup failed for " + link.channel() + ".", exception);
      return Optional.empty();
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      return Optional.empty();
    }
  }

  private static StreamLink normalized(StreamLink link) {
    return link.byId() ? link : new StreamLink(link.providerId(), normalizeLogin(link.channel()));
  }

  private Map<StreamLink, JsonObject> liveStreams(Collection<StreamLink> links)
      throws IOException, InterruptedException {
    List<StreamLink> unique =
        links.stream().map(TwitchStreamVerificationProvider::normalized).distinct().toList();
    if (unique.isEmpty()) {
      return Map.of();
    }
    String token = accessToken();
    Map<StreamLink, JsonObject> streams = new LinkedHashMap<>();
    for (int index = 0; index < unique.size(); index += MAX_STREAMS_PER_REQUEST) {
      var chunk = unique.subList(index, Math.min(index + MAX_STREAMS_PER_REQUEST, unique.size()));
      JsonObject body = fetchStreams(token, chunk);
      if (!body.has("data")) {
        continue;
      }
      for (var element : body.getAsJsonArray("data")) {
        var stream = element.getAsJsonObject();
        string(stream, "user_id")
            .ifPresent(
                id -> streams.put(new StreamLink(StreamProviderId.TWITCH, id, true), stream));
        string(stream, "user_login")
            .map(TwitchStreamVerificationProvider::normalizeLogin)
            .ifPresent(
                login -> streams.put(new StreamLink(StreamProviderId.TWITCH, login), stream));
      }
    }
    return streams;
  }

  private JsonObject fetchStreams(String token, List<StreamLink> links)
      throws IOException, InterruptedException {
    StringBuilder query = new StringBuilder("type=live&first=").append(links.size());
    for (var link : links) {
      query.append(link.byId() ? "&user_id=" : "&user_login=").append(encode(link.channel()));
    }
    URI uri = URI.create("https://api.twitch.tv/helix/streams?" + query);
    HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(REQUEST_TIMEOUT)
            .header("Client-Id", clientId)
            .header("Authorization", "Bearer " + token)
            .GET()
            .build();
    return JsonParser.parseString(transport.send(request)).getAsJsonObject();
  }

  private synchronized String accessToken() throws IOException, InterruptedException {
    if (!accessToken.isBlank() && tokenExpiresAt.isAfter(Instant.now().plusSeconds(60))) {
      return accessToken;
    }
    String body =
        "client_id="
            + encode(clientId)
            + "&client_secret="
            + encode(clientSecret)
            + "&grant_type=client_credentials";
    HttpRequest request =
        HttpRequest.newBuilder(TOKEN_URI)
            .timeout(REQUEST_TIMEOUT)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    JsonObject json = JsonParser.parseString(transport.send(request)).getAsJsonObject();
    accessToken = json.get("access_token").getAsString();
    int expiresIn = json.has("expires_in") ? json.get("expires_in").getAsInt() : 3600;
    tokenExpiresAt = Instant.now().plusSeconds(Math.max(60, expiresIn));
    return accessToken;
  }

  static LiveStreamMetadata metadataFromStream(StreamLink link, JsonObject stream) {
    String channel = string(stream, "user_login").orElse(link.channel());
    return new LiveStreamMetadata(
        channel,
        string(stream, "title").orElse(null),
        string(stream, "thumbnail_url")
            .map(TwitchStreamVerificationProvider::thumbnailUrl)
            .orElse(null),
        integer(stream, "viewer_count").orElse(null),
        instant(stream, "started_at").orElse(null),
        "https://twitch.tv/" + channel);
  }

  private static String thumbnailUrl(String template) {
    return template.replace("{width}", "1280").replace("{height}", "720");
  }

  private static Optional<String> string(JsonObject object, String name) {
    if (!object.has(name) || object.get(name).isJsonNull()) {
      return Optional.empty();
    }
    String value = object.get(name).getAsString();
    return value.isBlank() ? Optional.empty() : Optional.of(value);
  }

  private static Optional<Integer> integer(JsonObject object, String name) {
    if (!object.has(name) || object.get(name).isJsonNull()) {
      return Optional.empty();
    }
    return Optional.of(object.get(name).getAsInt());
  }

  private static Optional<Instant> instant(JsonObject object, String name) {
    try {
      return string(object, name).map(Instant::parse);
    } catch (DateTimeParseException exception) {
      return Optional.empty();
    }
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static String normalizeLogin(String value) {
    return value.trim().toLowerCase(Locale.ROOT);
  }

  private static Map<StreamLink, VerificationResult> offlineResults(
      Collection<StreamLink> links, String detail) {
    Map<StreamLink, VerificationResult> results = new LinkedHashMap<>();
    for (StreamLink link : links) {
      results.put(link, VerificationResult.offline(link.providerId(), detail));
    }
    return Map.copyOf(results);
  }

  private static Map<StreamLink, VerificationResult> unavailableResults(
      Collection<StreamLink> links, String detail) {
    Map<StreamLink, VerificationResult> results = new LinkedHashMap<>();
    for (StreamLink link : links) {
      results.put(link, VerificationResult.unavailable(link.providerId(), detail));
    }
    return Map.copyOf(results);
  }
}
