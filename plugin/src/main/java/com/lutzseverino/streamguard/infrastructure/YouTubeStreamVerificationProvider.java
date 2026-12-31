package com.lutzseverino.streamguard.infrastructure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lutzseverino.streamguard.application.LiveStreamMetadata;
import com.lutzseverino.streamguard.application.StreamMetadataProvider;
import com.lutzseverino.streamguard.application.StreamVerificationProvider;
import com.lutzseverino.streamguard.application.VerificationResult;
import com.lutzseverino.streamguard.domain.StreamLink;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a channel's live video in its uploads, then rechecks that video. Search would be simpler,
 * but Google allows only 100 searches a day by default. These calls cost 1 of 10,000 daily units
 * each.
 */
public final class YouTubeStreamVerificationProvider
    implements StreamVerificationProvider, StreamMetadataProvider {

  // Checks share requests, so a malformed ID from one player must never reach Google.
  private static final String VIDEO_ID = "([A-Za-z0-9_-]{11})(?![A-Za-z0-9_,-])";
  private static final Pattern YOUTUBE_WATCH_URL = Pattern.compile("[?&]v=" + VIDEO_ID);
  private static final Pattern YOUTUBE_SHORT_URL = Pattern.compile("youtu\\.be/" + VIDEO_ID);
  private static final Pattern YOUTUBE_LIVE_URL = Pattern.compile("youtube\\.com/live/" + VIDEO_ID);
  private static final Pattern YOUTUBE_CHANNEL_URL =
      Pattern.compile("youtube\\.com/channel/([^/?#]+)");
  private static final Pattern YOUTUBE_HANDLE_URL = Pattern.compile("youtube\\.com/@([^/?#]+)");
  private static final URI API = URI.create("https://www.googleapis.com/youtube/v3/");
  private static final int MAX_VIDEO_IDS_PER_REQUEST = 50;
  private final URI api;
  private final boolean enabled;
  private final String apiKey;
  private final HttpClient httpClient;
  private final Logger logger;
  private final Map<String, String> uploadsByChannel = new ConcurrentHashMap<>();
  private final Map<StreamLink, LiveVideo> liveVideos = new ConcurrentHashMap<>();

  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

  public YouTubeStreamVerificationProvider(boolean enabled, String apiKey) {
    this(enabled, apiKey, Logger.getLogger(YouTubeStreamVerificationProvider.class.getName()));
  }

  public YouTubeStreamVerificationProvider(boolean enabled, String apiKey, Logger logger) {
    this(enabled, apiKey, logger, API);
  }

  YouTubeStreamVerificationProvider(boolean enabled, String apiKey, Logger logger, URI api) {
    this.api = api;
    this.enabled = enabled;
    this.apiKey = apiKey == null ? "" : apiKey;
    this.httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
    this.logger = logger;
  }

  @Override
  public VerificationResult verify(StreamLink link) {
    return verifyAll(List.of(link)).get(link);
  }

  @Override
  public Map<StreamLink, VerificationResult> verifyAll(Collection<StreamLink> links) {
    if (!enabled) {
      return offlineResults(links, "YouTube verification is disabled.");
    }
    if (apiKey.isBlank()) {
      return offlineResults(links, "YouTube API key is missing.");
    }

    Map<StreamLink, VerificationResult> results = new LinkedHashMap<>();
    Map<StreamLink, List<String>> known = new LinkedHashMap<>();
    for (StreamLink link : links) {
      videoIdFromReference(link.channel())
          .or(() -> Optional.ofNullable(liveVideos.get(link)).map(LiveVideo::id))
          .ifPresent(videoId -> known.put(link, List.of(videoId)));
    }
    checkVideos(known, results);

    // A channel whose last live video ended may already be live on another one.
    Map<StreamLink, List<String>> uploads = new LinkedHashMap<>();
    for (StreamLink link : links) {
      boolean settled =
          results.containsKey(link)
              && (results.get(link).live()
                  || !results.get(link).available()
                  || videoIdFromReference(link.channel()).isPresent());
      if (!settled) {
        attempt(List.of(link), results, () -> uploads.put(link, recentUploads(link.channel())));
      }
    }
    checkVideos(uploads, results);
    return Map.copyOf(results);
  }

  @Override
  public Optional<LiveStreamMetadata> metadata(StreamLink link) {
    // Rechecks keep this current, so the live feed needs no calls of its own.
    if (!liveVideos.containsKey(link)) {
      VerificationResult result = verify(link);
      if (!result.available()) {
        logger.warning("No YouTube metadata for " + link.channel() + ". " + result.detail());
      }
    }
    return Optional.ofNullable(liveVideos.get(link))
        .map(video -> metadataFromVideo(video.id(), video.details()));
  }

  private void checkVideos(
      Map<StreamLink, List<String>> videoIds, Map<StreamLink, VerificationResult> results) {
    attempt(
        videoIds.keySet(),
        results,
        () -> {
          Map<String, JsonObject> details =
              videoDetails(videoIds.values().stream().flatMap(List::stream).toList());
          videoIds.forEach(
              (link, ids) -> {
                Optional<LiveVideo> live =
                    ids.stream()
                        .filter(id -> details.containsKey(id) && isLiveVideo(details.get(id)))
                        .findFirst()
                        .map(id -> new LiveVideo(id, details.get(id)));
                live.ifPresentOrElse(
                    video -> liveVideos.put(link, video), () -> liveVideos.remove(link));
                results.put(
                    link,
                    live.isPresent()
                        ? VerificationResult.live(link.providerId(), "YouTube stream is live.")
                        : VerificationResult.offline(
                            link.providerId(), "YouTube stream is not live."));
              });
        });
  }

  private static void attempt(
      Collection<StreamLink> links, Map<StreamLink, VerificationResult> results, Lookup lookup) {
    String failure;
    try {
      lookup.run();
      return;
    } catch (IOException exception) {
      failure = "YouTube verification failed: " + exception.getMessage();
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      failure = "YouTube verification was interrupted.";
    } catch (RuntimeException exception) {
      failure = "YouTube response could not be read.";
    }
    for (StreamLink link : links) {
      results.put(link, VerificationResult.unavailable(link.providerId(), failure));
    }
  }

  private Map<String, JsonObject> videoDetails(Collection<String> videoIds)
      throws IOException, InterruptedException {
    Map<String, JsonObject> detailsByVideoId = new LinkedHashMap<>();
    List<String> ids = videoIds.stream().distinct().toList();
    for (int index = 0; index < ids.size(); index += MAX_VIDEO_IDS_PER_REQUEST) {
      List<String> chunk =
          ids.subList(index, Math.min(index + MAX_VIDEO_IDS_PER_REQUEST, ids.size()));
      for (JsonObject video :
          items("videos?part=snippet,liveStreamingDetails&id=" + encode(String.join(",", chunk)))) {
        string(video, "id").ifPresent(videoId -> detailsByVideoId.put(videoId, video));
      }
    }
    return detailsByVideoId;
  }

  private List<String> recentUploads(String reference) throws IOException, InterruptedException {
    String uploads = uploadsPlaylist(reference);
    if (uploads == null) {
      return List.of();
    }
    return items("playlistItems?part=contentDetails&maxResults=50&playlistId=" + encode(uploads))
        .stream()
        .flatMap(item -> object(item, "contentDetails").stream())
        .flatMap(details -> string(details, "videoId").stream())
        .toList();
  }

  /** The playlist never changes for a channel. Null when YouTube does not know the channel. */
  private String uploadsPlaylist(String reference) throws IOException, InterruptedException {
    String channel = reference.trim();
    channel =
        channelIdFromUrl(channel)
            .or(() -> handleFromUrl(reference).map(handle -> "@" + handle))
            .orElse(channel);
    String known = uploadsByChannel.get(channel);
    if (known != null) {
      return known;
    }
    String filter =
        channel.startsWith("@")
            ? "&forHandle=" + encode(channel.substring(1))
            : "&id=" + encode(channel);
    Optional<String> uploads =
        items("channels?part=contentDetails" + filter).stream()
            .findFirst()
            .flatMap(item -> object(item, "contentDetails"))
            .flatMap(details -> object(details, "relatedPlaylists"))
            .flatMap(playlists -> string(playlists, "uploads"));
    if (uploads.isPresent()) {
      uploadsByChannel.put(channel, uploads.get());
    }
    return uploads.orElse(null);
  }

  private List<JsonObject> items(String request) throws IOException, InterruptedException {
    HttpRequest get =
        HttpRequest.newBuilder(api.resolve(request + "&key=" + encode(apiKey)))
            .timeout(REQUEST_TIMEOUT)
            .GET()
            .build();
    HttpResponse<String> response = httpClient.send(get, HttpResponse.BodyHandlers.ofString());
    // A channel that never uploaded has no playlist yet.
    if (response.statusCode() == 404) {
      return List.of();
    }
    if (response.statusCode() < 200 || response.statusCode() >= 300) {
      throw new IOException("YouTube returned HTTP " + response.statusCode());
    }
    JsonObject body = JsonParser.parseString(response.body()).getAsJsonObject();
    if (!body.has("items")) {
      return List.of();
    }
    List<JsonObject> items = new ArrayList<>();
    body.getAsJsonArray("items").forEach(item -> items.add(item.getAsJsonObject()));
    return items;
  }

  private static Map<StreamLink, VerificationResult> offlineResults(
      Collection<StreamLink> links, String detail) {
    Map<StreamLink, VerificationResult> results = new LinkedHashMap<>();
    for (StreamLink link : links) {
      results.put(link, VerificationResult.offline(link.providerId(), detail));
    }
    return Map.copyOf(results);
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  static LiveStreamMetadata metadataFromVideo(String videoId, JsonObject details) {
    JsonObject snippet = object(details, "snippet").orElse(new JsonObject());
    JsonObject liveStreamingDetails =
        object(details, "liveStreamingDetails").orElse(new JsonObject());
    return new LiveStreamMetadata(
        null,
        string(snippet, "title").orElse(null),
        thumbnail(snippet).orElse(null),
        integerString(liveStreamingDetails, "concurrentViewers").orElse(null),
        instant(liveStreamingDetails, "actualStartTime").orElse(null),
        "https://youtube.com/watch?v=" + videoId);
  }

  private static boolean isLiveVideo(JsonObject video) {
    return object(video, "snippet")
        .flatMap(snippet -> string(snippet, "liveBroadcastContent"))
        .filter("live"::equals)
        .isPresent();
  }

  private static Optional<String> videoIdFromReference(String value) {
    return firstMatch(YOUTUBE_WATCH_URL, value)
        .or(() -> firstMatch(YOUTUBE_SHORT_URL, value))
        .or(() -> firstMatch(YOUTUBE_LIVE_URL, value));
  }

  private static Optional<String> channelIdFromUrl(String value) {
    return firstMatch(YOUTUBE_CHANNEL_URL, value);
  }

  private static Optional<String> handleFromUrl(String value) {
    return firstMatch(YOUTUBE_HANDLE_URL, value);
  }

  private static Optional<String> firstMatch(Pattern pattern, String value) {
    Matcher matcher = pattern.matcher(value);
    return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
  }

  private static Optional<String> thumbnail(JsonObject snippet) {
    return object(snippet, "thumbnails")
        .flatMap(
            thumbnails ->
                object(thumbnails, "maxres")
                    .or(() -> object(thumbnails, "high"))
                    .or(() -> object(thumbnails, "medium"))
                    .or(() -> object(thumbnails, "default")))
        .flatMap(thumbnail -> string(thumbnail, "url"));
  }

  private static Optional<JsonObject> object(JsonObject object, String name) {
    if (!object.has(name) || object.get(name).isJsonNull() || !object.get(name).isJsonObject()) {
      return Optional.empty();
    }
    return Optional.of(object.getAsJsonObject(name));
  }

  private static Optional<String> string(JsonObject object, String name) {
    if (!object.has(name) || object.get(name).isJsonNull()) {
      return Optional.empty();
    }
    String value = object.get(name).getAsString();
    return value.isBlank() ? Optional.empty() : Optional.of(value);
  }

  private static Optional<Integer> integerString(JsonObject object, String name) {
    return string(object, name)
        .flatMap(
            value -> {
              try {
                return Optional.of(Integer.parseInt(value));
              } catch (NumberFormatException exception) {
                return Optional.empty();
              }
            });
  }

  private static Optional<Instant> instant(JsonObject object, String name) {
    try {
      return string(object, name).map(Instant::parse);
    } catch (DateTimeParseException exception) {
      return Optional.empty();
    }
  }

  private record LiveVideo(String id, JsonObject details) {}

  @FunctionalInterface
  private interface Lookup {
    void run() throws IOException, InterruptedException;
  }
}
