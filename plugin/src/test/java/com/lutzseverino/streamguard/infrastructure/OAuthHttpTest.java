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
import com.lutzseverino.streamguard.application.OAuthProvider;
import com.lutzseverino.streamguard.config.StreamGuardSettings.OAuth;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.i18n.MessageService;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpCookie;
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
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

final class OAuthHttpTest {
  private static final UUID PLAYER = UUID.randomUUID();
  private static final String TITLE = "<img src='x' onerror=\"bad\">&";
  private static final String FORM_TYPE = "application/x-www-form-urlencoded";
  private static final String UNTRUSTED = "This link is invalid. Request a new one in Minecraft.";
  private volatile Instant now = Instant.EPOCH;
  private final Clock clock =
      new Clock() {
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
          return Clock.fixed(now, zone);
        }

        public Instant instant() {
          return now;
        }
      };
  private final HttpClient browser = HttpClient.newHttpClient();
  private final ExecutorService workers = Executors.newCachedThreadPool();
  private final Logger logger = Logger.getAnonymousLogger();
  private final ByteArrayOutputStream logs = new ByteArrayOutputStream();
  private final StreamHandler capture = new StreamHandler(logs, new SimpleFormatter());
  private final List<String> events = new CopyOnWriteArrayList<>();
  private final List<StreamProviderId> authorizations = new CopyOnWriteArrayList<>();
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
    var clients =
        OAuthProviders.load(
            settings,
            Files.createDirectory(temp.resolve("plugin")),
            logger,
            request -> {
              destinations.add(request.uri().toString());
              assertEquals(Duration.ofSeconds(8), request.timeout().orElseThrow());
              return dispatch(provider, fakeProvider, request);
            });
    var providers = new HashMap<StreamProviderId, OAuthProvider>();
    clients.forEach(
        (id, client) ->
            providers.put(
                id,
                new OAuthProvider() {
                  public String authorize(String state, String challenge) {
                    authorizations.add(id);
                    return client.authorize(state, challenge);
                  }

                  public Grant exchange(String code, String verifier) {
                    return client.exchange(code, verifier);
                  }
                }));
    linking =
        new OAuthLinking(
            clock,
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
    var messages = new MessageService(temp.toFile(), "en_US", "en_US");
    handler = new OAuthHttpHandler(settings, linking, messages::page);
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
    return check(dispatch(server, handler, request.build()), status);
  }

  private HttpResponse<String> post(String path, String cookie, String type, String body)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(settings.origin() + path))
            .timeout(Duration.ofSeconds(6))
            .POST(HttpRequest.BodyPublishers.ofString(body));
    if (cookie != null) request.header("Cookie", cookie);
    if (type != null) request.header("Content-Type", type);
    return dispatch(server, handler, request.build());
  }

  private HttpResponse<String> check(HttpResponse<String> response, int status) {
    assertEquals(status, response.statusCode());
    assertEquals("no-store", header(response, "Cache-Control"));
    assertEquals("no-referrer", header(response, "Referrer-Policy"));
    assertEquals("DENY", header(response, "X-Frame-Options"));
    assertEquals(
        "default-src 'none'; base-uri 'none'; frame-ancestors 'none'",
        header(response, "Content-Security-Policy"));
    if (status == 400) {
      assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
      untrusted(response.body());
    }
    if (status != 303) assertTrue(response.headers().firstValue("Location").isEmpty());
    return response;
  }

  private static String header(HttpResponse<?> response, String name) {
    return response.headers().firstValue(name).orElseThrow();
  }

  private static void untrusted(String page) {
    assertTrue(page.contains("lang=\"en-US\""));
    assertTrue(page.contains("<body><p>" + UNTRUSTED + "</p></body>"));
    assertFalse(page.contains("player"));
    assertFalse(page.contains(PLAYER.toString()));
  }

  private static String startPath(StreamProviderId id) {
    return "/oauth/" + id.value() + "/start";
  }

  private String link(StreamProviderId id) {
    String url = handler.create(PLAYER, "player", id, "es_ES").orElseThrow();
    assertTrue(url.startsWith(settings.origin() + startPath(id) + "?attempt="));
    return url.substring(settings.origin().length());
  }

  private String proof(HttpResponse<String> page) {
    String html = page.body();
    var field =
        Pattern.compile("<input type=\"hidden\" name=\"proof\" value=\"([a-zA-Z0-9_-]{22})\">")
            .matcher(html);
    assertTrue(field.find());
    String proof = field.group(1);
    assertEquals(html.indexOf(proof), html.lastIndexOf(proof));
    assertEquals(html.indexOf("<input"), html.lastIndexOf("<input"));
    assertEquals(html.indexOf("<button"), html.lastIndexOf("<button"));
    String secret = cookie(page).split("=")[1];
    assertFalse(html.contains(secret));
    assertNotEquals(proof, secret);
    return proof;
  }

  private HttpResponse<String> submit(StreamProviderId id, HttpResponse<String> page)
      throws Exception {
    return post(startPath(id), cookie(page), FORM_TYPE, "proof=" + proof(page));
  }

  private HttpResponse<String> start(StreamProviderId id) throws Exception {
    var page = send("GET", link(id), null, 200);
    var redirect = check(submit(id, page), 303);
    assertNotEquals(cookie(page), cookie(redirect));
    assertNotEquals(proof(page), state(redirect));
    assertFalse(header(redirect, "Location").contains(cookie(page).split("=")[1]));
    return redirect;
  }

  private String cookieName(StreamProviderId id) {
    return settings.cookieName() + "-" + id.value();
  }

  private String cookie(HttpResponse<?> response) {
    String value = header(response, "Set-Cookie");
    var provider = new StreamProviderId(response.request().uri().getPath().split("/")[2]);
    assertTrue(value.startsWith(cookieName(provider) + "="));
    assertTrue(value.split(";")[0].split("=")[1].matches("[a-zA-Z0-9_-]{22}"));
    assertTrue(value.matches(".*; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=[0-9]+"));
    assertFalse(value.contains("Domain"));
    return value.split(";")[0];
  }

  private static String success(StreamProviderId id) {
    return "Se ha vinculado la cuenta de " + id.displayName() + " al jugador de Minecraft player.";
  }

  private static String failure(StreamProviderId id) {
    return "No se ha podido vincular la cuenta de "
        + id.displayName()
        + " al jugador de Minecraft player.";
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
        cookieName(id) + "=; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=0",
        header(response, "Set-Cookie"));
    assertTrue(header(response, "Content-Type").startsWith("text/html"));
    String page = response.body();
    assertFalse(page.contains("bad.test"));
    assertFalse(page.contains("private-"));
    assertFalse(page.contains("<script"));
    return page;
  }

  @ParameterizedTest
  @CsvSource({
    "es_ES, Vas a vincular tu cuenta de %s al jugador de Minecraft Alex., 'Continúa solo si eres tú. Si no, cierra esta página.', Continuar",
    "ca_ES, Vincularàs el teu compte de %s al jugador de Minecraft Alex., 'Continua només si ets tu. Si no, tanca aquesta pàgina.', Continua",
    "en_US, You&#39;re about to link your %s account to Minecraft player Alex., 'Continue only if this is you. Otherwise, close this page.', Continue"
  })
  void openingALinkOnlyAsksForConfirmation(
      String locale, String confirmation, String warning, String button) throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      String url = handler.create(PLAYER, "Alex", id, locale).orElseThrow();
      var page = send("GET", url.substring(settings.origin().length()), null, 200);
      String html = page.body();
      int question = html.indexOf(confirmation.formatted(id.displayName()));
      int caution = html.indexOf(warning);
      assertTrue(
          question >= 0 && caution > question && html.indexOf(">" + button + "</button>") > caution,
          "Expected confirmation, warning and button in order");
      assertTrue(html.contains("lang=\"" + locale.replace('_', '-') + "\""));
      assertTrue(html.contains("name=\"viewport\""));
      assertTrue(html.contains("<title>"));
      assertTrue(html.contains("method=\"post\" action=\"/oauth/" + id.value() + "/start\""));
      assertFalse(html.contains("<script"));
      assertFalse(html.contains("state="));
      assertFalse(html.contains("code_challenge"));
      assertFalse(html.contains(PLAYER.toString()));
      assertFalse(html.contains(url.split("=")[1]));
      proof(page);
      assertTrue(header(page, "Set-Cookie").endsWith("Max-Age=600"));
      assertTrue(events.isEmpty());
      assertTrue(destinations.isEmpty());
      assertTrue(authorizations.isEmpty());
    }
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
      String page =
          callback(
              id,
              state,
              "other=x; " + cookie(response),
              "code=private-code%2B%26&scope=extra&iss=google&authuser=1&player=wrong");
      assertTrue(page.contains(success(id)));
      assertFalse(page.contains("wrong"));
      assertFalse(page.contains("streamer"));
      assertFalse(page.contains("&lt;img"));
      assertTrue(header(response, "Set-Cookie").endsWith("Max-Age=600"));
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

  private final class Browser {
    private final Map<String, String> cookies = new HashMap<>();

    private String cookieHeader() {
      return cookies.isEmpty() ? null : String.join("; ", cookies.values());
    }

    private HttpResponse<String> receive(HttpResponse<String> response) {
      for (String value : response.headers().allValues("Set-Cookie")) {
        HttpCookie cookie = HttpCookie.parse(value).get(0);
        String name = cookie.getName();
        if (cookie.getMaxAge() == 0) cookies.remove(name);
        else cookies.put(name, name + "=" + cookie.getValue());
      }
      return response;
    }

    HttpResponse<String> get(String path, int status) throws Exception {
      return receive(send("GET", path, cookieHeader(), status));
    }

    String open(String url) throws Exception {
      return proof(get(url, 200));
    }

    String proceed(StreamProviderId id, String proof) throws Exception {
      return state(
          receive(check(post(startPath(id), cookieHeader(), FORM_TYPE, "proof=" + proof), 303)));
    }

    String callback(StreamProviderId id, String state, String result) throws Exception {
      identity =
          id.equals(TWITCH)
              ? "{\"client_id\":\"tw\",\"user_id\":\"123\",\"login\":\"streamer\"}"
              : "{\"items\":[{\"id\":\"UC123\",\"snippet\":{\"title\":\"Streamer\"}}]}";
      String path = "/oauth/" + id.value() + "/callback?state=" + state + "&" + result;
      return get(path, 200).body();
    }

    void finish(StreamProviderId id, String state) throws Exception {
      assertTrue(callback(id, state, "code=private-code").contains(success(id)));
      assertEquals(
          PLAYER
              + "/player/"
              + id.value()
              + "/"
              + (id.equals(TWITCH) ? "123/streamer" : "UC123/Streamer"),
          linked);
    }
  }

  @ParameterizedTest
  @CsvSource({
    "twitch,youtube,false",
    "youtube,twitch,false",
    "twitch,youtube,true",
    "youtube,twitch,true"
  })
  void bothTabsCanContinueBeforeEitherCallback(
      StreamProviderId first, StreamProviderId second, boolean reverseCallbacks) throws Exception {
    mount();
    var tabs = new Browser();
    String firstLink = link(first);
    String secondLink = link(second);
    String firstProof = tabs.open(firstLink);
    String secondProof = tabs.open(secondLink);
    String firstState = tabs.proceed(first, firstProof);
    String secondState = tabs.proceed(second, secondProof);
    if (reverseCallbacks) {
      tabs.finish(second, secondState);
      tabs.finish(first, firstState);
    } else {
      tabs.finish(first, firstState);
      tabs.finish(second, secondState);
    }
    assertEquals(List.of(Outcome.LINKED, Outcome.LINKED), outcomes);
    assertTrue(tabs.cookies.isEmpty());
  }

  @ParameterizedTest
  @CsvSource({
    "twitch,youtube,code=private-code,LINKED",
    "youtube,twitch,code=private-code,LINKED",
    "twitch,youtube,error=access_denied,CANCELLED",
    "youtube,twitch,error=server_error,PROVIDER_FAILURE",
    "twitch,youtube,code=,INVALID"
  })
  void oneCallbackLeavesTheOtherConfirmationAndCallbackUsable(
      StreamProviderId first, StreamProviderId second, String result, Outcome expected)
      throws Exception {
    mount();
    var tabs = new Browser();
    String firstLink = link(first);
    String secondLink = link(second);
    String firstProof = tabs.open(firstLink);
    String secondProof = tabs.open(secondLink);
    tabs.callback(first, tabs.proceed(first, firstProof), result);
    assertEquals(List.of(expected), outcomes);
    tabs.finish(second, tabs.proceed(second, secondProof));
    assertEquals(List.of(expected, Outcome.LINKED), outcomes);
    assertTrue(tabs.cookies.isEmpty());
  }

  @Test
  void reachingOneDeadlineLeavesTheYoungerTabUsable() throws Exception {
    mount();
    var tabs = new Browser();
    String twitch = link(TWITCH);
    now = now.plusSeconds(60);
    String youtube = tabs.open(link(YOUTUBE));
    now = now.plusSeconds(540);
    tabs.get(twitch, 400);
    tabs.finish(YOUTUBE, tabs.proceed(YOUTUBE, youtube));
    assertEquals(List.of(Outcome.LINKED), outcomes);
  }

  @Test
  void onlyExactRoutesAndMethodsAreServed() throws Exception {
    mount();
    for (String path :
        List.of(
            "/oauth/twitch/start",
            "/oauth/twitch/callback",
            "/oauth/youtube/start",
            "/oauth/youtube/callback")) {
      for (String method : List.of("POST", "HEAD", "PUT")) {
        boolean start = path.endsWith("/start");
        if (start && method.equals("POST")) {
          send(method, path, null, 400);
        } else {
          assertEquals(start ? "GET, POST" : "GET", header(send(method, path, null, 405), "Allow"));
        }
      }
      send("GET", path + "/", null, 404);
      send("GET", path.replace("oauth", "%6fauth"), null, 404);
      untrusted(send("GET", path, null, path.endsWith("/start") ? 400 : 200).body());
    }
    send("GET", "/oauth/manual/start", null, 404);
    assertTrue(events.isEmpty());
  }

  @Test
  void previewsAndInvalidRequestsLeaveTheFirstBrowsersFormUsable() throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      var other = id.equals(TWITCH) ? YOUTUBE : TWITCH;
      String path = startPath(id);
      String link = link(id);
      String token = link.split("=")[1];
      var first = send("GET", link, null, 200);
      var forwarded = send("GET", link, null, 200);
      String cookie = cookie(first);
      String body = "proof=" + proof(first);
      assertNotEquals(proof(first), proof(forwarded));
      assertNotEquals(cookie, cookie(forwarded));
      send("GET", link.replace(path, startPath(other)), null, 400);
      send("GET", link + "&attempt=" + token, null, 400);
      send("GET", link + "&redirect=https://bad.test", null, 400);
      send("GET", path + "?attempt=", null, 400);
      check(post(startPath(other), cookie, FORM_TYPE, body), 400);
      String renamed = cookieName(other) + "=" + cookie.split("=")[1];
      check(post(startPath(other), renamed, FORM_TYPE, body), 400);
      check(post(path, renamed, FORM_TYPE, body), 400);
      check(post(path, null, FORM_TYPE, body), 400);
      check(post(path, cookie(forwarded), FORM_TYPE, body), 400);
      check(post(path, cookie + "; " + cookie, FORM_TYPE, body), 400);
      check(post(path, cookie + "; " + cookieName(id) + " =other", FORM_TYPE, body), 400);
      check(post(link, cookie, FORM_TYPE, body), 400);
      for (String type :
          new String[] {null, "text/plain", FORM_TYPE + "; other=x", FORM_TYPE + "; charset="}) {
        check(post(path, cookie, type, body), 400);
      }
      for (String malformed :
          List.of(
              "",
              "proof",
              "proof=",
              "proof=%",
              "proof=%xx",
              "proof=" + token,
              "attempt=" + proof(first),
              body + "&",
              body + "&" + body,
              body + "&player=Alex",
              body + "x".repeat(4096))) {
        check(post(path, cookie, FORM_TYPE, malformed), 400);
      }
      assertTrue(events.isEmpty());
      var redirect =
          check(post(path, "other=x; " + cookie, FORM_TYPE + "; charset=UTF-8", body), 303);
      check(submit(id, first), 400);
      check(submit(id, forwarded), 400);
      send("GET", link, null, 400);
      untrusted(callback(id, state(redirect), cookie, "code=private-code"));
      untrusted(finish(id, redirect));
      capture.flush();
      assertEquals("", logs.toString(UTF_8));
      assertTrue(events.isEmpty());
    }
  }

  @Test
  void onlyTheOldestFormIsEvicted() throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      String link = link(id);
      var oldest = send("GET", link, null, 200);
      var second = send("GET", link, null, 200);
      for (int i = 0; i < 7; i++) send("GET", link, null, 200);
      check(submit(id, oldest), 400);
      check(submit(id, second), 303);
    }
  }

  @Test
  void onlyOneBrowserCanClaimAnAttempt() throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      String link = link(id);
      var first = send("GET", link, null, 200);
      var second = send("GET", link, null, 200);
      authorizations.clear();
      var barrier = new CyclicBarrier(2);
      var contender =
          workers.submit(
              () -> {
                barrier.await(3, TimeUnit.SECONDS);
                return submit(id, first);
              });
      barrier.await(3, TimeUnit.SECONDS);
      var a = submit(id, second);
      var b = contender.get(5, TimeUnit.SECONDS);
      var winner = check(a.statusCode() == 303 ? a : b, 303);
      check(winner == a ? b : a, 400);
      assertEquals(List.of(id), authorizations);
      assertTrue(
          callback(id, state(winner), cookie(winner), "error=server_error").contains(failure(id)));
    }
    assertTrue(events.isEmpty());
  }

  @Test
  void bothCookiesCountDownFromTheCommandAndTheCallbackCannotExtendIt() throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      String link = link(id);
      now = now.plusMillis(123_500);
      var form = send("GET", link, null, 200);
      assertTrue(header(form, "Set-Cookie").endsWith("Max-Age=476"));
      now = now.plusMillis(475_500);
      var start = check(submit(id, form), 303);
      assertTrue(header(start, "Set-Cookie").endsWith("Max-Age=1"));
      now = now.plusSeconds(1);
      untrusted(finish(id, start));
    }
    assertTrue(events.isEmpty());
  }

  @Test
  void backwardClockChangesCapTheLifetimeOfBothBrowserSteps() throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      String link = link(id);
      now = now.minusSeconds(30);
      var page = send("GET", link, null, 200);
      assertTrue(header(page, "Set-Cookie").endsWith("Max-Age=600"));
      now = now.minusSeconds(30);
      var redirect = check(submit(id, page), 303);
      assertTrue(header(redirect, "Set-Cookie").endsWith("Max-Age=600"));
      now = now.plusSeconds(600);
      untrusted(finish(id, redirect));
    }
    assertTrue(events.isEmpty());
  }

  @Test
  void expiredOrReplacedAttemptsAndSessionsCannotContinue() throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      for (Runnable invalidate :
          List.<Runnable>of(
              () -> now = now.plusSeconds(600),
              () -> linking.invalidate(PLAYER),
              () -> session = null,
              () -> session = "second",
              () -> link(id))) {
        session = "first";
        String link = link(id);
        var page = send("GET", link, null, 200);
        invalidate.run();
        check(submit(id, page), 400);
        send("GET", link, null, 400);
        session = "first";
        var issued = start(id);
        invalidate.run();
        untrusted(finish(id, issued));
      }
    }
    var page = send("GET", link(TWITCH), null, 200);
    linking.shutdown();
    check(submit(TWITCH, page), 400);
    assertTrue(events.isEmpty());
  }

  @Test
  void hostilePlayerNamesStayLiteralOnBothPages() throws Exception {
    mount();
    String name = TITLE + "<red>{provider}{player}</red>";
    String escaped =
        "&lt;img src=&#39;x&#39; onerror=&quot;bad&quot;&gt;&amp;&lt;red&gt;{provider}{player}&lt;/red&gt;";
    for (var id : List.of(TWITCH, YOUTUBE)) {
      String url = handler.create(PLAYER, name, id, "en_US").orElseThrow();
      var page = send("GET", url.substring(settings.origin().length()), null, 200);
      assertTrue(page.body().contains("Minecraft player " + escaped + "."));
      assertFalse(page.body().contains("<img"));
      var redirect = check(submit(id, page), 303);
      String result =
          callback(id, state(redirect), cookie(redirect), "error=access_denied&player=wrong");
      assertTrue(
          result.contains(
              "Linking "
                  + id.displayName()
                  + " to Minecraft player "
                  + escaped
                  + " was cancelled."));
      assertFalse(result.contains("<img"));
      assertFalse(result.contains("wrong"));
    }
  }

  @Test
  void wrongPathOrBrowserBurnsTheStateWithoutCallingProvider() throws Exception {
    mount();
    for (StreamProviderId id : List.of(TWITCH, YOUTUBE)) {
      StreamProviderId other = id.equals(TWITCH) ? YOUTUBE : TWITCH;
      var mixed = start(id);
      untrusted(finish(other, mixed));
      untrusted(finish(id, mixed));
      var issuedForId = start(id);
      String renamed = cookieName(other) + "=" + cookie(issuedForId).split("=")[1];
      untrusted(callback(other, state(issuedForId), renamed, "code=private-code"));
      untrusted(finish(id, issuedForId));
      String otherAttempt = linking.create(UUID.randomUUID(), "player", id, "es_ES").orElseThrow();
      var first = start(id);
      untrusted(
          callback(
              id, state(first), cookie(first), "attempt=" + otherAttempt + "&code=private-code"));
      var otherBrowser = send("GET", startPath(id) + "?attempt=" + otherAttempt, null, 200);
      for (String bad : new String[] {null, cookieName(id) + "=wrong", cookie(otherBrowser)}) {
        var issued = start(id);
        untrusted(callback(id, state(issued), bad, "code=private-code"));
        untrusted(finish(id, issued));
      }
      for (String missing : List.of("scope=ignored", "code=", "error=", "code=a&code=b")) {
        var issued = start(id);
        untrusted(callback(id, state(issued), cookie(issued), missing));
        untrusted(finish(id, issued));
      }
    }
    assertTrue(events.isEmpty());
    assertTrue(outcomes.stream().allMatch(outcome -> outcome == Outcome.INVALID));
  }

  @Test
  void cancelledOrFailedAuthorizationIsTerminalAndDescriptionsStayPrivate() throws Exception {
    mount();
    for (var id : List.of(TWITCH, YOUTUBE)) {
      for (String error : List.of("access_denied", "server_error")) {
        var start = start(id);
        String page =
            callback(
                id,
                state(start),
                cookie(start),
                "error=" + error + "&error_description=private-description");
        assertTrue(
            page.contains(
                error.equals("access_denied")
                    ? "Se ha cancelado la vinculación de "
                        + id.displayName()
                        + " con el jugador de Minecraft player."
                    : failure(id)));
        untrusted(finish(id, start));
      }
    }
    assertTrue(events.isEmpty());
    assertEquals(
        List.of(
            Outcome.CANCELLED,
            Outcome.PROVIDER_FAILURE,
            Outcome.CANCELLED,
            Outcome.PROVIDER_FAILURE),
        outcomes);
    capture.flush();
    assertEquals("", logs.toString(UTF_8));
  }

  @Test
  void identityMustBelongToEnrolledClientAndHaveAChannel() throws Exception {
    mount();
    identity = "{\"client_id\":\"other\",\"user_id\":\"123\",\"login\":\"name\"}";
    assertTrue(finish(TWITCH, start(TWITCH)).contains(failure(TWITCH)));
    assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    events.clear();
    identity = "{\"items\":[]}";
    assertTrue(finish(YOUTUBE, start(YOUTUBE)).contains(failure(YOUTUBE)));
    assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    events.clear();
    identity = "private-malformed";
    assertTrue(finish(YOUTUBE, start(YOUTUBE)).contains(failure(YOUTUBE)));
    assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    assertEquals(
        List.of(Outcome.PROVIDER_FAILURE, Outcome.NO_CHANNEL, Outcome.PROVIDER_FAILURE), outcomes);
    assertNull(linked);
  }

  @ParameterizedTest
  @ValueSource(strings = {"twitch", "youtube"})
  void everyCommitResultRevokesButOnlyLinkedReportsSuccess(String provider) throws Exception {
    mount();
    var id = new StreamProviderId(provider);
    if (id.equals(YOUTUBE))
      identity = "{\"items\":[{\"id\":\"UC123\",\"snippet\":{\"title\":\"Streamer\"}}]}";
    for (Commit result : new Commit[] {Commit.TAKEN, Commit.FAILED, null, Commit.LINKED}) {
      events.clear();
      commit = result;
      revokeFails = result == Commit.LINKED;
      var start = start(id);
      String page = finish(id, start);
      assertTrue(page.contains(result == Commit.LINKED ? success(id) : failure(id)));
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
      untrusted(finish(TWITCH, issued));
      assertEquals(List.of("POST token", "GET identity"), events);
    } finally {
      release.countDown();
    }
    assertTrue(first.get(5, TimeUnit.SECONDS).contains(success(TWITCH)));
    assertEquals(List.of(Outcome.LINKED), outcomes);
    assertEquals(List.of("POST token", "GET identity", "commit", "POST revoke"), events);
  }

  @ParameterizedTest
  @ValueSource(strings = {"twitch", "youtube"})
  void invalidationDuringIdentityLookupPreventsCommitAndStillRevokes(String provider)
      throws Exception {
    mount();
    var id = new StreamProviderId(provider);
    if (id.equals(YOUTUBE))
      identity = "{\"items\":[{\"id\":\"UC123\",\"snippet\":{\"title\":\"Streamer\"}}]}";
    for (Runnable invalidate :
        List.<Runnable>of(
            () -> linking.invalidate(PLAYER),
            () -> session = null,
            () -> now = now.plusSeconds(600),
            () -> session = "second",
            () -> linking.create(PLAYER, "player", id, "es_ES"))) {
      session = "first";
      events.clear();
      duringLookup = invalidate;
      assertTrue(finish(id, start(id)).contains(failure(id)));
      assertEquals(List.of("POST token", "GET identity", "POST revoke"), events);
    }
    assertNull(linked);
    assertEquals(Collections.nCopies(5, Outcome.INVALID), outcomes);
  }

  @Test
  void invalidTokenResponseNeverReachesLookupAndCannotBeRetried() throws Exception {
    mount();
    invalidTokenReply = true;
    var start = start(TWITCH);
    assertTrue(finish(TWITCH, start).contains(failure(TWITCH)));
    untrusted(finish(TWITCH, start));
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
