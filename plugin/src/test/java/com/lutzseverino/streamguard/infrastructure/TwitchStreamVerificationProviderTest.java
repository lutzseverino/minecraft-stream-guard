package com.lutzseverino.streamguard.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.lutzseverino.streamguard.application.LiveStreamMetadata;
import com.lutzseverino.streamguard.domain.StreamLink;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

final class TwitchStreamVerificationProviderTest {

  @Test
  void mapsHelixStreamMetadataIntoLiveFeedMetadata() {
    LiveStreamMetadata metadata =
        TwitchStreamVerificationProvider.metadataFromStream(
            new StreamLink(StreamProviderId.TWITCH, "fallback"),
            JsonParser.parseString(
                    """
                        {
                          "user_login": "redstonerhea",
                          "title": "Building a trading hall",
                          "viewer_count": 1284,
                          "started_at": "2026-06-26T10:24:00Z",
                          "thumbnail_url": "https://static-cdn.jtvnw.net/previews-ttv/live_user_redstonerhea-{width}x{height}.jpg"
                        }
                        """)
                .getAsJsonObject());

    assertEquals("Building a trading hall", metadata.title());
    assertEquals(
        "https://static-cdn.jtvnw.net/previews-ttv/live_user_redstonerhea-1280x720.jpg",
        metadata.thumbnailUrl());
    assertEquals(1284, metadata.viewerCount());
    assertEquals("2026-06-26T10:24:00Z", metadata.liveSince().toString());
    assertEquals("https://twitch.tv/redstonerhea", metadata.url());
    assertEquals("redstonerhea", metadata.channel());
  }

  @Test
  void batchesStableIdsAndLoginsAndMatchesTheRightIdentityAfterRename() {
    List<String> queries = new ArrayList<>();
    var provider =
        new TwitchStreamVerificationProvider(
            true,
            "client",
            "secret",
            Logger.getAnonymousLogger(),
            request -> {
              if (request.method().equals("POST")) {
                return "{\"access_token\":\"test\"}";
              }
              queries.add(request.uri().getQuery());
              return """
                  {"data":[
                    {"user_id":"123","user_login":"renamed"},
                    {"user_id":"456","user_login":"previous"},
                    {"user_id":"999"}
                  ]}
                  """;
            });
    var stable = new StreamLink(StreamProviderId.TWITCH, "123", true);
    var missingLogin = new StreamLink(StreamProviderId.TWITCH, "999", true);
    var numericLogin = new StreamLink(StreamProviderId.TWITCH, "123");
    var previous = new StreamLink(StreamProviderId.TWITCH, "PREVIOUS");
    var links = new ArrayList<>(List.of(stable, numericLogin, previous, missingLogin, previous));
    for (int i = 0; i < 97; i++) {
      links.add(new StreamLink(StreamProviderId.TWITCH, "login" + i));
    }
    var results = provider.verifyAll(links);
    assertEquals(2, queries.size());
    assertEquals(100, filterCount(queries.get(0)));
    assertEquals(1, filterCount(queries.get(1)));
    assertTrue(queries.get(0).contains("&user_id=123&"));
    assertTrue(queries.get(0).contains("&user_login=123&"));
    assertTrue(queries.get(0).contains("&user_login=previous&"));
    assertTrue(results.get(stable).live());
    assertTrue(results.get(previous).live());
    assertFalse(results.get(numericLogin).live());
    assertTrue(results.get(missingLogin).live());
    var metadata = provider.metadata(stable).orElseThrow();
    assertEquals("renamed", metadata.channel());
    assertEquals("https://twitch.tv/renamed", metadata.url());
    assertEquals("type=live&first=1&user_id=123", queries.get(2));
    assertTrue(provider.metadata(missingLogin).isEmpty());
  }

  private static long filterCount(String query) {
    return Arrays.stream(query.split("&")).filter(part -> part.startsWith("user_")).count();
  }
}
