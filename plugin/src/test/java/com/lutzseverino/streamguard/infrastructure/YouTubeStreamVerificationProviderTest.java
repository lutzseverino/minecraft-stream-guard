package com.lutzseverino.streamguard.infrastructure;

import static com.lutzseverino.streamguard.domain.StreamProviderId.YOUTUBE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.lutzseverino.streamguard.application.CachingStreamMetadataProvider;
import com.lutzseverino.streamguard.application.CachingStreamVerificationProvider;
import com.lutzseverino.streamguard.application.LiveStreamMetadata;
import com.lutzseverino.streamguard.application.VerificationResult.Outcome;
import com.lutzseverino.streamguard.domain.StreamLink;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

final class YouTubeStreamVerificationProviderTest {

  @Test
  void mapsVideoDetailsIntoLiveFeedMetadata() {
    LiveStreamMetadata metadata =
        YouTubeStreamVerificationProvider.metadataFromVideo(
            "jfKfPfyJRdk",
            JsonParser.parseString(
                    """
                        {
                          "snippet": {
                            "title": "Hardcore live",
                            "thumbnails": {
                              "high": { "url": "https://example.com/high.jpg" }
                            }
                          },
                          "liveStreamingDetails": {
                            "actualStartTime": "2026-06-26T10:24:00Z",
                            "concurrentViewers": "612"
                          }
                        }
                        """)
                .getAsJsonObject());

    assertEquals("Hardcore live", metadata.title());
    assertEquals("https://example.com/high.jpg", metadata.thumbnailUrl());
    assertEquals(612, metadata.viewerCount());
    assertEquals("2026-06-26T10:24:00Z", metadata.liveSince().toString());
    assertEquals("https://youtube.com/watch?v=jfKfPfyJRdk", metadata.url());
  }

  /**
   * Six hours at the default settings, with ten live players, ten waiting ones and the live wall.
   */
  @Test
  void anEveningWithTwentyPlayersFitsGooglesDefaultQuota() throws Exception {
    try (var youtube = new YouTubeStandIn()) {
      var time = new AtomicReference<>(Instant.parse("2026-12-31T18:00:00Z"));
      var clock =
          new Clock() {
            @Override
            public ZoneId getZone() {
              return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
              return this;
            }

            @Override
            public Instant instant() {
              return time.get();
            }
          };
      var provider = youtube.provider();
      var checks =
          new CachingStreamVerificationProvider(
              provider, clock, Duration.ofSeconds(60), Duration.ofSeconds(120));
      var wall = new CachingStreamMetadataProvider(provider, clock, Duration.ofSeconds(60));
      var live = new ArrayList<StreamLink>();
      var everyone = new ArrayList<StreamLink>();
      for (int player = 0; player < 20; player++) {
        String channel = "UC" + player;
        for (int video = 0; video < 30; video++) {
          youtube.upload(channel, "old" + player + "-" + video, "none");
        }
        var link = new StreamLink(YOUTUBE, player % 2 == 0 ? channel : "@" + channel);
        everyone.add(link);
        if (player < 10) {
          youtube.upload(channel, "first" + player, "live");
          live.add(link);
        }
      }

      for (int minute = 0; minute < 360; minute++) {
        if (minute == 180) {
          for (int player = 0; player < 10; player++) {
            youtube.state.put("first" + player, "none");
            youtube.upload("UC" + player, "second" + player, "live");
          }
        }
        var results = checks.verifyAll(everyone);
        for (var link : everyone) {
          assertEquals(live.contains(link), results.get(link).live(), link + " at " + minute);
        }
        for (var link : live) {
          assertTrue(wall.metadata(link).isPresent());
        }
        time.updateAndGet(now -> now.plusSeconds(60));
      }

      assertEquals(0, youtube.searches.get());
      assertTrue(youtube.units.get() < 4_000, "used " + youtube.units.get() + " units");
    }
  }

  @Test
  void findsTheNextStreamAndKeepsFailuresApartFromOffline() throws Exception {
    try (var youtube = new YouTubeStandIn()) {
      var provider = youtube.provider();
      var streamer = new StreamLink(YOUTUBE, "https://www.youtube.com/@UCstreamer/live");
      var newcomer = new StreamLink(YOUTUBE, "UCnewcomer");
      var unknown = new StreamLink(YOUTUBE, "@nobody");
      youtube.channels.add("UCnewcomer");
      youtube.upload("UCstreamer", "today-video", "live");
      youtube.upload("UCstreamer", "tomorrow", "upcoming");

      var malformed = new StreamLink(YOUTUBE, "https://youtu.be/" + "today-video,".repeat(60));

      var results = provider.verifyAll(List.of(streamer, newcomer, unknown, malformed));
      assertEquals(Outcome.OFFLINE, results.get(malformed).outcome());
      assertTrue(results.get(streamer).live());
      assertEquals(Outcome.OFFLINE, results.get(newcomer).outcome());
      assertEquals(Outcome.OFFLINE, results.get(unknown).outcome());
      assertEquals(
          "https://youtube.com/watch?v=today-video",
          provider.metadata(streamer).orElseThrow().url());

      youtube.failing = true;
      assertEquals(Outcome.UNAVAILABLE, provider.verify(streamer).outcome());
      assertEquals(Outcome.UNAVAILABLE, provider.verify(newcomer).outcome());
      youtube.failing = false;
      assertTrue(provider.verify(streamer).live());

      youtube.state.put("today-video", "none");
      assertEquals(Outcome.OFFLINE, provider.verify(streamer).outcome());
      assertTrue(provider.metadata(streamer).isEmpty());
      youtube.state.put("tomorrow", "live");
      assertTrue(provider.verify(streamer).live());

      var video = new StreamLink(YOUTUBE, "https://youtu.be/today-video");
      int before = youtube.units.get();
      assertEquals(Outcome.OFFLINE, provider.verify(video).outcome());
      assertEquals(1, youtube.units.get() - before);
    }
  }

  /** Answers the calls the provider makes in Google's documented format and counts their cost. */
  private static final class YouTubeStandIn implements AutoCloseable {
    static {
      // Without this, every reply waits 40 ms for the client's delayed acknowledgement.
      System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    private final Set<String> channels = new HashSet<>();
    private final Map<String, List<String>> uploads = new HashMap<>();
    private final Map<String, String> state = new HashMap<>();
    private final AtomicInteger units = new AtomicInteger();
    private final AtomicInteger searches = new AtomicInteger();
    private volatile boolean failing;
    private final HttpServer server =
        HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);

    YouTubeStandIn() throws IOException {
      server.createContext("/", this::answer);
      server.start();
    }

    YouTubeStreamVerificationProvider provider() {
      return new YouTubeStreamVerificationProvider(
          true,
          "key",
          Logger.getAnonymousLogger(),
          URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"));
    }

    void upload(String channel, String video, String broadcast) {
      channels.add(channel);
      uploads.computeIfAbsent(channel, ignored -> new ArrayList<>()).add(0, video);
      state.put(video, broadcast);
    }

    private void answer(HttpExchange exchange) throws IOException {
      units.incrementAndGet();
      Map<String, String> query = new HashMap<>();
      for (String pair : exchange.getRequestURI().getQuery().split("&")) {
        query.put(pair.split("=")[0], pair.split("=")[1]);
      }
      List<String> items = null;
      switch (exchange.getRequestURI().getPath()) {
        case "/channels" -> {
          String channel = query.getOrDefault("id", query.get("forHandle"));
          items =
              channels.contains(channel)
                  ? List.of(
                      "{'contentDetails':{'relatedPlaylists':{'uploads':'UU" + channel + "'}}}")
                  : List.of();
        }
        case "/playlistItems" -> {
          var videos = uploads.get(query.get("playlistId").substring(2));
          if (videos != null) {
            items =
                videos.stream().map(id -> "{'contentDetails':{'videoId':'" + id + "'}}").toList();
          }
        }
        case "/videos" ->
            items =
                Stream.of(query.get("id").split(","))
                    .map(
                        id ->
                            "{'id':'%s','snippet':{'title':'%s','liveBroadcastContent':'%s'}}"
                                .formatted(id, id, state.get(id)))
                    .toList();
        default -> searches.incrementAndGet();
      }
      byte[] body = ("{'items':" + items + "}").replace('\'', '"').getBytes(UTF_8);
      int status = failing ? 503 : items == null ? 404 : items.size() > 50 ? 400 : 200;
      exchange.sendResponseHeaders(status, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    }

    @Override
    public void close() {
      server.stop(0);
    }
  }
}
