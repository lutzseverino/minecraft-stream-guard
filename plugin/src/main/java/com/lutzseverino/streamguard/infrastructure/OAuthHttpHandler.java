package com.lutzseverino.streamguard.infrastructure;

import com.lutzseverino.streamguard.application.OAuthLinking;
import com.lutzseverino.streamguard.config.StreamGuardSettings.OAuth;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

public final class OAuthHttpHandler implements HttpHandler {
  private static final int MAX_FORM_BYTES = 256;
  private static final Pattern FORM_TYPE =
      Pattern.compile(
          "application/x-www-form-urlencoded(?:\\s*;\\s*charset\\s*=\\s*(?:[a-z0-9._-]+|\"[a-z0-9._-]+\"))?",
          Pattern.CASE_INSENSITIVE);

  public interface Text {
    String render(String locale, String key, Map<String, String> placeholders);
  }

  private final OAuth settings;
  private final OAuthLinking linking;
  private final Text text;

  public OAuthHttpHandler(OAuth settings, OAuthLinking linking, Text text) {
    if (!settings.enabled()) {
      throw new IllegalArgumentException("Invalid oauth.enabled");
    }
    this.settings = settings;
    this.linking = linking;
    this.text = text;
  }

  public Optional<String> create(
      UUID player, String name, StreamProviderId provider, String locale) {
    return linking
        .create(player, name, provider, locale)
        .map(token -> settings.origin() + "/oauth/" + provider.value() + "/start?attempt=" + token);
  }

  @Override
  public void handle(HttpExchange exchange) throws IOException {
    try (exchange) {
      var headers = exchange.getResponseHeaders();
      headers.set("Cache-Control", "no-store");
      headers.set("Referrer-Policy", "no-referrer");
      headers.set("X-Frame-Options", "DENY");
      headers.set(
          "Content-Security-Policy", "default-src 'none'; base-uri 'none'; frame-ancestors 'none'");
      String path = exchange.getRequestURI().getRawPath();
      StreamProviderId provider =
          switch (path) {
            case "/oauth/twitch/start", "/oauth/twitch/callback" -> StreamProviderId.TWITCH;
            case "/oauth/youtube/start", "/oauth/youtube/callback" -> StreamProviderId.YOUTUBE;
            default -> null;
          };
      if (provider == null) {
        exchange.sendResponseHeaders(404, -1);
        return;
      }
      String method = exchange.getRequestMethod();
      boolean callback = path.endsWith("/callback");
      String query = exchange.getRequestURI().getRawQuery();
      if ("GET".equals(method)) {
        if (callback) {
          callback(exchange, provider, query);
        } else {
          confirmation(exchange, provider, path, query);
        }
      } else if (!callback && "POST".equals(method)) {
        submit(exchange, provider);
      } else {
        headers.set("Allow", callback ? "GET" : "GET, POST");
        exchange.sendResponseHeaders(405, -1);
      }
    }
  }

  private void confirmation(
      HttpExchange exchange, StreamProviderId provider, String path, String query)
      throws IOException {
    var confirmation = linking.start(provider, field(query, "attempt"));
    if (confirmation.isEmpty()) {
      untrusted(exchange, 400);
      return;
    }
    var form = confirmation.get();
    setCookie(exchange, provider, form.browserKey(), form.seconds());
    String locale = form.locale();
    var values = Map.of("provider", provider.displayName(), "player", form.playerName());
    page(
        exchange,
        200,
        locale,
        """
        <p>%s</p>
        <p>%s</p>
        <form method="post" action="%s">
        <input type="hidden" name="proof" value="%s">
        <button type="submit">%s</button>
        </form>
        """
            .formatted(
                escape(text.render(locale, "confirmation", values)),
                escape(text.render(locale, "warning", values)),
                escape(path),
                escape(form.proof()),
                escape(text.render(locale, "continue", values))));
  }

  private void submit(HttpExchange exchange, StreamProviderId provider) throws IOException {
    List<String> types = exchange.getRequestHeaders().getOrDefault("Content-Type", List.of());
    if (exchange.getRequestURI().getRawQuery() != null
        || types.size() != 1
        || !FORM_TYPE.matcher(types.get(0)).matches()) {
      untrusted(exchange, 400);
      return;
    }
    byte[] body = exchange.getRequestBody().readNBytes(MAX_FORM_BYTES + 1);
    String proof =
        body.length > MAX_FORM_BYTES
            ? null
            : field(new String(body, StandardCharsets.UTF_8), "proof");
    var confirmed = linking.confirm(provider, proof, browserKey(exchange, provider));
    if (confirmed.isEmpty()) {
      untrusted(exchange, 400);
      return;
    }
    var start = confirmed.get();
    setCookie(exchange, provider, start.browserKey(), start.seconds());
    exchange.getResponseHeaders().set("Location", start.authorization());
    exchange.sendResponseHeaders(303, -1);
  }

  private static String field(String raw, String name) {
    if (raw == null || raw.contains("&")) {
      return null;
    }
    String[] pair = raw.split("=", 2);
    try {
      return pair.length == 2 && name.equals(URLDecoder.decode(pair[0], StandardCharsets.UTF_8))
          ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8)
          : null;
    } catch (IllegalArgumentException malformed) {
      return null;
    }
  }

  private void callback(HttpExchange exchange, StreamProviderId provider, String raw)
      throws IOException {
    setCookie(exchange, provider, "", 0);
    var params = query(raw);
    var result =
        linking.callback(
            provider,
            params.get("state"),
            browserKey(exchange, provider),
            params.get("code"),
            params.get("error"));
    if (result.playerName() == null) {
      untrusted(exchange, 200);
      return;
    }
    String key =
        switch (result.outcome()) {
          case LINKED -> "result.success";
          case CANCELLED -> "result.cancelled";
          default -> "result.failure";
        };
    message(
        exchange,
        200,
        result.locale(),
        key,
        Map.of("provider", result.provider().displayName(), "player", result.playerName()));
  }

  private static Map<String, String> query(String raw) {
    if (raw == null) {
      return Map.of();
    }
    Map<String, String> params = new HashMap<>();
    boolean invalid = false;
    for (String pair : raw.split("&")) {
      String[] parts = pair.split("=", 2);
      String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
      if (!List.of("attempt", "code", "state", "error").contains(key)) {
        continue;
      }
      String value = parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
      if (params.put(key, value) != null) {
        if (key.equals("state")) {
          return Map.of();
        }
        invalid = true;
      }
    }
    if (invalid || params.containsKey("attempt")) {
      params.remove("code");
      params.remove("error");
    }
    return params;
  }

  private String cookieName(StreamProviderId provider) {
    return settings.cookieName() + "-" + provider.value();
  }

  private String browserKey(HttpExchange exchange, StreamProviderId provider) {
    String name = cookieName(provider);
    String key = null;
    for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
      for (String part : header.split(";")) {
        String[] cookie = part.trim().split("=", 2);
        if (cookie[0].trim().equals(name)) {
          if (key != null || cookie.length != 2 || !cookie[0].equals(name)) {
            return null;
          }
          key = cookie[1];
        }
      }
    }
    return key;
  }

  private void setCookie(
      HttpExchange exchange, StreamProviderId provider, String value, int seconds) {
    exchange
        .getResponseHeaders()
        .set(
            "Set-Cookie",
            cookieName(provider)
                + "="
                + value
                + "; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age="
                + seconds);
  }

  private void untrusted(HttpExchange exchange, int status) throws IOException {
    message(exchange, status, linking.defaultLocale(), "untrusted", Map.of());
  }

  private void message(
      HttpExchange exchange, int status, String locale, String key, Map<String, String> values)
      throws IOException {
    page(exchange, status, locale, "<p>" + escape(text.render(locale, key, values)) + "</p>");
  }

  private static String escape(String text) {
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }

  private void page(HttpExchange exchange, int status, String locale, String content)
      throws IOException {
    byte[] body =
        """
        <!doctype html>
        <html lang="%s">
        <head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>StreamGuard</title>
        </head>
        <body>%s</body>
        </html>
        """
            .formatted(escape(locale.replace('_', '-')), content)
            .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
    exchange.sendResponseHeaders(status, body.length);
    exchange.getResponseBody().write(body);
  }
}
