package com.lutzseverino.streamguard.infrastructure;

import static com.lutzseverino.streamguard.domain.StreamProviderId.TWITCH;
import static com.lutzseverino.streamguard.domain.StreamProviderId.YOUTUBE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.application.OAuthLinking;
import com.lutzseverino.streamguard.application.OAuthLinking.Commit;
import com.lutzseverino.streamguard.application.OAuthLinking.Outcome;
import com.lutzseverino.streamguard.config.StreamGuardSettings.OAuth;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

final class OAuthHttpTest {
  private static final UUID PLAYER = UUID.randomUUID();
  private static final String TITLE = "<img src='x' onerror=\"bad\">&";
  private final HttpClient browser = HttpClient.newHttpClient();
  private final ExecutorService workers = Executors.newCachedThreadPool();
  private final Logger logger = Logger.getAnonymousLogger();
  private final ByteArrayOutputStream logs = new ByteArrayOutputStream();
  private final StreamHandler capture = new StreamHandler(logs, new SimpleFormatter());
  private final List<String> events = new CopyOnWriteArrayList<>();
  private final List<String> destinations = new CopyOnWriteArrayList<>();
  private final List<Outcome> outcomes = new CopyOnWriteArrayList<>();
  private HttpHandler fakeProvider;
  private HttpServer server;
  private HttpServer provider;
  private OAuthHttpHandler handler;
  private OAuthLinking linking;
  private OAuth settings;
  private volatile Map<String, String> tokenForm;
  private volatile Map<String, String> revokeForm;
  private volatile String identityAuth;
  private volatile String linked;
  private volatile String identity =
      "{\"client_id\":\"tw\",\"user_id\":\"123\",\"login\":\"streamer\"}";
  private volatile boolean revokeFails;
  private volatile boolean invalidTokenReply;
  private volatile Commit commit = Commit.LINKED;
  private volatile Runnable duringLookup = () -> {};
  private volatile String session = "first";
  @TempDir Path temp;

  private HttpServer server() throws IOException {
    HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.setExecutor(workers);
    return http;
  }

  private static String base(HttpServer http) {
    return "http://127.0.0.1:" + http.getAddress().getPort();
  }

  @BeforeEach
  void setup() throws IOException {
    logger.setUseParentHandlers(false);
    logger.addHandler(capture);
    fakeProvider =
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          String method = exchange.getRequestMethod();
          String body = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
          String reply;
          int status = 200;
          if (path.endsWith("/token")) {
            events.add(method + " token");
            tokenForm = form(body);
            reply = invalidTokenReply ? "private-secret" : "{\"access_token\":\"private-token\"}";
          } else if (path.endsWith("/revoke")) {
            events.add(method + " revoke");
            revokeForm = form(body);
            if (revokeFails) status = 500;
            reply = "private-token";
          } else {
            events.add(method + " identity");
            identityAuth = exchange.getRequestHeaders().getFirst("Authorization");
            duringLookup.run();
            reply = identity;
          }
          byte[] bytes = reply.getBytes(UTF_8);
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        };
    try {
      server = server();
    } catch (SocketException denied) {
      if (!"Operation not permitted".equals(denied.getMessage())) throw denied;
      System.err.println("Loopback denied by sandbox. Exercising both HTTP handlers in memory.");
      return;
    }
    provider = server();
    provider.createContext("/", fakeProvider);
    provider.start();
  }

  @AfterEach
  void stop() {
    if (server != null) server.stop(0);
    if (provider != null) provider.stop(0);
    workers.shutdownNow();
    capture.close();
  }

  private void mount(String origin, String cookie, String twitch, String youtube) throws Exception {
    Path file =
        Files.writeString(
            temp.resolve("credentials.json"),
            """
      {"twitch":{"clientId":"tw","clientSecret":"private-secret","redirectUri":"%s"},
       "youtube":{"clientId":"yt","clientSecret":"private-secret","redirectUri":"%s"}}
      """
                .formatted(twitch, youtube));
    settings = new OAuth(true, origin, cookie, file.toString());
    var providers =
        OAuthProviders.load(
            settings,
            Files.createDirectory(temp.resolve("plugin")),
            logger,
            request -> {
              destinations.add(request.uri().toString());
              assertEquals(Duration.ofSeconds(8), request.timeout().orElseThrow());
              return dispatch(provider, fakeProvider, request);
            });
    linking =
        new OAuthLinking(
            Clock.systemUTC(),
            id -> Optional.ofNullable(session),
            (id, name, platform, account, title) -> {
              events.add("commit");
              linked = id + "/" + name + "/" + platform.value() + "/" + account + "/" + title;
              if (commit == null) throw new IOException("private-secret");
              return commit;
            },
            (id, result) -> {
              assertEquals(PLAYER, id);
              outcomes.add(result.outcome());
            },
            providers,
            "en_US");
    handler =
        new OAuthHttpHandler(
            settings,
            linking,
            (locale, outcome, values) ->
                locale
                    + " "
                    + outcome
                    + " "
                    + values.get("provider")
                    + " "
                    + values.get("account"));
    if (server != null) {
      server.createContext("/", handler);
      server.start();
    }
  }

  private static Map<String, String> form(String encoded) {
    Map<String, String> values = new HashMap<>();
    for (String pair : encoded.split("&")) {
      String[] parts = pair.split("=", 2);
      assertNull(values.put(parts[0], URLDecoder.decode(parts[1], UTF_8)));
    }
    return values;
  }

  private HttpResponse<String> dispatch(
      HttpServer target, HttpHandler targetHandler, HttpRequest request)
      throws IOException, InterruptedException {
    if (target == null) return new MemoryExchange(request, targetHandler);
    URI uri = request.uri();
    URI local =
        URI.create(
            base(target)
                + uri.getRawPath()
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
    return browser.send(
        HttpRequest.newBuilder(request, (name, value) -> true).uri(local).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> send(String method, String path, String cookie, int status)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(settings.origin() + path))
            .timeout(Duration.ofSeconds(6))
            .method(method, HttpRequest.BodyPublishers.noBody());
    if (cookie != null) request.header("Cookie", cookie);
    var response = dispatch(server, handler, request.build());
    assertEquals(status, response.statusCode());
    assertEquals("no-store", header(response, "Cache-Control"));
    assertEquals("no-referrer", header(response, "Referrer-Policy"));
    if (status != 302) assertTrue(response.headers().firstValue("Location").isEmpty());
    return response;
  }

  private static String header(HttpResponse<?> response, String name) {
    return response.headers().firstValue(name).orElseThrow();
  }

  private HttpResponse<String> start(StreamProviderId id) throws Exception {
    String url = handler.create(PLAYER, "player", id, "es_ES").orElseThrow();
    assertTrue(url.startsWith(settings.origin() + "/oauth/" + id.value() + "/start?attempt="));
    return send(
        "GET", url.substring(settings.origin().length()) + "&redirect=https://bad.test", null, 302);
  }

  private String cookie(HttpResponse<?> response) {
    String value = header(response, "Set-Cookie");
    assertTrue(value.startsWith(settings.cookieName() + "="));
    assertTrue(value.endsWith("; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=600"));
    assertFalse(value.contains("Domain"));
    return value.split(";")[0];
  }

  private String callback(StreamProviderId id, String state, String cookie, String rest)
      throws Exception {
    var response =
        send(
            "GET",
            "/oauth/"
                + id.value()
                + "/callback?state="
                + state
                + "&"
                + rest
                + "&redirect=https://bad.test",
            cookie,
            200);
    assertEquals(
        settings.cookieName() + "=; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=0",
        header(response, "Set-Cookie"));
    assertTrue(header(response, "Content-Type").startsWith("text/html"));
    String page = response.body();
    assertFalse(page.contains("bad.test"));
    assertFalse(page.contains("private-"));
    assertFalse(page.contains("<script"));
    return page;
  }

  @ParameterizedTest
  @CsvFileSource(resources = "/oauth.csv")
  void bothProvidersProveAndRevoke(String origin, String cookieName, String twitch, String youtube)
      throws Exception {
    mount(origin, cookieName, twitch, youtube);
    for (StreamProviderId id : List.of(TWITCH, YOUTUBE)) {
      boolean tw = id.equals(TWITCH);
      events.clear();
      destinations.clear();
      identity =
          tw
              ? """
        {"client_id":"tw","user_id":"123","login":"streamer"}
        """
              : """
        {"items":[{"id":"UC123","snippet":{"title":"<img src='x' onerror=\\"bad\\">&"}},{"id":"ignored"}]}
        """;
      var response = start(id);
      String location = header(response, "Location");
      assertEquals(
          tw
              ? "https://id.twitch.tv/oauth2/authorize"
              : "https://accounts.google.com/o/oauth2/v2/auth",
          location.split("\\?")[0]);
      Map<String, String> params = form(URI.create(location).getRawQuery());
      String state = params.remove("state");
      String challenge = params.remove("code_challenge");
      assertTrue(state.matches("[a-zA-Z0-9_-]{22}"));
      assertNotEquals(state, cookie(response).split("=")[1]);
      assertEquals("S256", params.remove("code_challenge_method"));
      assertEquals("code", params.remove("response_type"));
      assertEquals(tw ? twitch : youtube, params.remove("redirect_uri"));
      assertEquals(tw ? "tw" : "yt", params.remove("client_id"));
      assertEquals(
          tw
              ? Map.of("scope", "openid", "force_verify", "true")
              : Map.of(
                  "scope",
                  "https://www.googleapis.com/auth/youtube.readonly",
                  "access_type",
                  "online",
                  "prompt",
                  "select_account consent",
                  "include_granted_scopes",
                  "false"),
          params);
      String page = callback(id, state, "other=x; " + cookie(response), "code=private-code%2B%26");
      assertTrue(
          page.contains(
              "es_ES LINKED "
                  + id.displayName()
                  + " "
                  + (tw ? "streamer" : "&lt;img src=&#39;x&#39; onerror=&quot;bad&quot;&gt;&amp;")),
          page);
      assertFalse(page.contains(state));
      assertFalse(page.contains("<img"));
      assertEquals(
          PLAYER + "/player/" + id.value() + "/" + (tw ? "123/streamer" : "UC123/" + TITLE),
          linked);
      assertEquals(List.of("POST token", "GET identity", "commit", "POST revoke"), events);
      assertEquals(
          tw
              ? List.of(
                  "https://id.twitch.tv/oauth2/token",
                  "https://id.twitch.tv/oauth2/validate",
                  "https://id.twitch.tv/oauth2/revoke")
              : List.of(
                  "https://oauth2.googleapis.com/token",
                  "https://www.googleapis.com/youtube/v3/channels?part=id,snippet&mine=true",
                  "https://oauth2.googleapis.com/revoke"),
          destinations);
      String verifier = tokenForm.remove("code_verifier");
      assertTrue(verifier.matches("[a-zA-Z0-9_-]{43}"));
      assertEquals(
          challenge,
          Base64.getUrlEncoder()
              .withoutPadding()
              .encodeToString(
                  MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(UTF_8))));
      assertEquals(
          Map.of(
              "client_id",
              tw ? "tw" : "yt",
              "client_secret",
              "private-secret",
              "grant_type",
              "authorization_code",
              "code",
              "private-code+&",
              "redirect_uri",
              tw ? twitch : youtube),
          tokenForm);
      assertEquals((tw ? "OAuth " : "Bearer ") + "private-token", identityAuth);
      assertEquals(
          tw
              ? Map.of("client_id", "tw", "token", "private-token")
              : Map.of("token", "private-token"),
          revokeForm);
    }
    assertEquals(List.of(Outcome.LINKED, Outcome.LINKED), outcomes);
  }

  private void mount() throws Exception {
    String origin = "https://stream.example.test";
    mount(
        origin,
        "__Host-example-oauth",
        origin + "/oauth/twitch/callback",
        origin + "/oauth/youtube/callback");
  }

  private static String state(HttpResponse<?> response) {
    return form(URI.create(header(response, "Location")).getRawQuery()).get("state");
  }

  private String finish(StreamProviderId id, HttpResponse<?> start) throws Exception {
    return callback(id, state(start), cookie(start), "code=private-code");
  }

  @Test
  void onlyExactGetRoutesAreServed() throws Exception {
    mount();
    for (String path :
        List.of(
            "/oauth/twitch/start",
            "/oauth/twitch/callback",
            "/oauth/youtube/start",
            "/oauth/youtube/callback")) {
      for (String method : List.of("POST", "HEAD", "PUT")) {
        assertEquals("GET", header(send(method, path, null, 405), "Allow"));
      }
      send("GET", path + "/", null, 404);
      send("GET", path.replace("oauth", "%6fauth"), null, 404);
      assertTrue(send("GET", path, null, 200).body().contains("en_US INVALID"));
    }
    send("GET", "/oauth/manual/start", null, 404);
    assertTrue(events.isEmpty());
  }

  @Test
  void wrongPathOrBrowserBurnsTheStateWithoutCallingProvider() throws Exception {
    mount();
    for (StreamProviderId id : List.of(TWITCH, YOUTUBE)) {
      StreamProviderId other = id.equals(TWITCH) ? YOUTUBE : TWITCH;
      String token = linking.create(PLAYER, "player", id, "es_ES").orElseThrow();
      var wrongPath = send("GET", "/oauth/" + other.value() + "/start?attempt=" + token, null, 200);
      assertTrue(wrongPath.body().contains("INVALID"));
      var mixed = start(id);
      assertTrue(finish(other, mixed).contains("INVALID"));
      assertTrue(finish(id, mixed).contains("INVALID"));
      String otherAttempt = linking.create(UUID.randomUUID(), "player", id, "es_ES").orElseThrow();
      var first = start(id);
      assertTrue(
          callback(
                  id, state(first), cookie(first), "attempt=" + otherAttempt + "&code=private-code")
              .contains("INVALID"));
      var otherBrowser =
          send("GET", "/oauth/" + id.value() + "/start?attempt=" + otherAttempt, null, 302);
      for (String bad :
          new String[] {null, settings.cookieName() + "=wrong", cookie(otherBrowser)}) {
        var issued = start(id);
        assertTrue(callback(id, state(issued), bad, "code=private-code").contains("es_ES INVALID"));
        assertTrue(finish(id, issued).contains("en_US INVALID"));
      }
    }
    assertTrue(events.isEmpty());
    assertTrue(outcomes.stream().allMatch(outcome -> outcome == Outcome.INVALID));
  }

  @Test
  void cancelledOrFailedAuthorizationIsTerminalAndDescriptionsStayPrivate() throws Exception {
    mount();
    for (String error : List.of("access_denied", "server_error")) {
      var start = start(TWITCH);
      String page =
          callback(
              TWITCH,
              state(start),
              cookie(start),
              "error=" + error + "&error_description=private-description");
      assertTrue(
          page.contains(
              error.equals("access_denied") ? "es_ES CANCELLED" : "es_ES PROVIDER_FAILURE"));
      assertTrue(finish(TWITCH, start).contains("INVALID"));
    }
    assertTrue(events.isEmpty());
    assertEquals(List.of(Outcome.CANCELLED, Outcome.PROVIDER_FAILURE), outcomes);
    capture.flush();
    assertEquals("", logs.toString(UTF_8));
  }

  @Test
  void identityMustBelongToEnrolledClientAndHaveAChannel() throws Exception {
    mount();
    identity = "{\"client_id\":\"other\",\"user_id\":\"123\",\"login\":\"name\"}";
    assertTrue(finish(TWITCH, start(TWITCH)).contains("PROVIDER_FAILURE"));
    assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    events.clear();
    identity = "{\"items\":[]}";
    assertTrue(finish(YOUTUBE, start(YOUTUBE)).contains("NO_CHANNEL"));
    assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    events.clear();
    identity = "private-malformed";
    assertTrue(finish(YOUTUBE, start(YOUTUBE)).contains("PROVIDER_FAILURE"));
    assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    assertEquals(
        List.of(Outcome.PROVIDER_FAILURE, Outcome.NO_CHANNEL, Outcome.PROVIDER_FAILURE), outcomes);
    assertNull(linked);
  }

  @Test
  void everyCommitResultRevokesButOnlyLinkedReportsSuccess() throws Exception {
    mount();
    for (Commit result : new Commit[] {Commit.TAKEN, Commit.FAILED, null, Commit.LINKED}) {
      events.clear();
      commit = result;
      revokeFails = result == Commit.LINKED;
      var start = start(TWITCH);
      String page = finish(TWITCH, start);
      assertTrue(page.contains("es_ES " + (result == null ? "FAILED" : result.name())));
      assertEquals(List.of("POST token", "GET identity", "commit", "POST revoke"), events);
      assertEquals("private-token", revokeForm.get("token"));
      capture.flush();
      String captured = logs.toString(UTF_8);
      for (String secret :
          List.of(
              "private-",
              state(start),
              cookie(start).split("=")[1],
              tokenForm.get("code_verifier"))) {
        assertFalse(captured.contains(secret));
        assertFalse(page.contains(secret));
      }
    }
    assertTrue(logs.toString(UTF_8).contains("revocation failed"));
    assertEquals(List.of(Outcome.TAKEN, Outcome.FAILED, Outcome.FAILED, Outcome.LINKED), outcomes);
  }

  @Test
  void concurrentReplayLosesBeforeFirstExchangeCompletes() throws Exception {
    mount();
    CountDownLatch arrived = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    duringLookup =
        () -> {
          arrived.countDown();
          try {
            assertTrue(release.await(5, TimeUnit.SECONDS));
          } catch (InterruptedException stopped) {
            throw new AssertionError(stopped);
          }
        };
    var issued = start(TWITCH);
    var first = workers.submit(() -> finish(TWITCH, issued));
    try {
      assertTrue(arrived.await(3, TimeUnit.SECONDS));
      assertTrue(finish(TWITCH, issued).contains("INVALID"));
      assertEquals(List.of("POST token", "GET identity"), events);
    } finally {
      release.countDown();
    }
    assertTrue(first.get(5, TimeUnit.SECONDS).contains("LINKED"));
    assertEquals(List.of(Outcome.LINKED), outcomes);
    assertEquals(List.of("POST token", "GET identity", "commit", "POST revoke"), events);
  }

  @Test
  void invalidationDuringIdentityLookupPreventsCommitAndStillRevokes() throws Exception {
    mount();
    for (Runnable invalidate :
        List.<Runnable>of(
            () -> linking.invalidate(PLAYER),
            () -> session = null,
            () -> session = "second",
            () -> linking.create(PLAYER, "player", YOUTUBE, "es_ES"))) {
      session = "first";
      events.clear();
      duringLookup = invalidate;
      assertTrue(finish(TWITCH, start(TWITCH)).contains("es_ES INVALID"));
      assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    }
    assertNull(linked);
    assertEquals(Collections.nCopies(4, Outcome.INVALID), outcomes);
  }

  @Test
  void invalidTokenResponseNeverReachesLookupAndCannotBeRetried() throws Exception {
    mount();
    invalidTokenReply = true;
    var start = start(TWITCH);
    assertTrue(finish(TWITCH, start).contains("PROVIDER_FAILURE"));
    assertTrue(finish(TWITCH, start).contains("INVALID"));
    assertEquals(List.of("POST token"), events);
    assertEquals(List.of(Outcome.PROVIDER_FAILURE), outcomes);
    capture.flush();
    assertEquals("", logs.toString(UTF_8));
  }

  @Test
  void providerExceptionsAndEnrollmentDescriptionsDoNotCarrySecrets() {
    var enrollment =
        new OAuthProviders.Enrollment(
            "tw", "private-secret", "https://stream.example.test/oauth/twitch/callback");
    assertFalse(enrollment.toString().contains("private-secret"));
    var client =
        new OAuthClient(
            TWITCH,
            enrollment,
            logger,
            request -> {
              throw new IOException("private-code private-verifier private-secret");
            });
    var failure =
        assertThrows(
            IllegalStateException.class, () -> client.exchange("private-code", "private-verifier"));
    assertFalse(failure.toString().contains("private-"));
    assertNull(failure.getCause());
  }
}
