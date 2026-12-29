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

public final class OAuthHttpHandler implements HttpHandler {
  private final OAuth settings;
  private final OAuthLinking linking;
  private final OAuthLinking.Text text;

  public OAuthHttpHandler(OAuth settings, OAuthLinking linking, OAuthLinking.Text text) {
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
      boolean callback = path.endsWith("/callback");
      if (callback) {
        setCookie(exchange, "", 0);
      }
      if (!"GET".equals(exchange.getRequestMethod())) {
        headers.set("Allow", "GET");
        exchange.sendResponseHeaders(405, -1);
        return;
      }
      Map<String, String> params = query(exchange.getRequestURI().getRawQuery());
      if (callback) {
        String code = params.containsKey("attempt") ? null : params.get("code");
        page(
            exchange,
            linking.callback(
                provider, params.get("state"), browserKey(exchange), code, params.get("error")));
      } else {
        OAuthLinking.Start start = linking.start(provider, params.get("attempt"));
        if (start.failure() != null) {
          page(exchange, start.failure());
          return;
        }
        setCookie(exchange, start.browserKey(), OAuthLinking.LIFETIME_SECONDS);
        headers.set("Location", start.authorization());
        exchange.sendResponseHeaders(302, -1);
      }
    }
  }

  private static Map<String, String> query(String raw) {
    if (raw == null) {
      return Map.of();
    }
    Map<String, String> params = new HashMap<>();
    for (String pair : raw.split("&")) {
      String[] parts = pair.split("=", 2);
      String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
      if (!List.of("attempt", "code", "state", "error").contains(key)) {
        continue;
      }
      String value = parts.length == 2 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
      if (params.put(key, value) != null) {
        return Map.of();
      }
    }
    return params;
  }

  private String browserKey(HttpExchange exchange) {
    String prefix = settings.cookieName() + "=";
    String key = null;
    for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
      for (String part : header.split(";")) {
        String cookie = part.trim();
        if (cookie.startsWith(prefix)) {
          if (key != null) {
            return null;
          }
          key = cookie.substring(prefix.length());
        }
      }
    }
    return key;
  }

  private void setCookie(HttpExchange exchange, String value, int seconds) {
    exchange
        .getResponseHeaders()
        .set(
            "Set-Cookie",
            settings.cookieName()
                + "="
                + value
                + "; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age="
                + seconds);
  }

  private void page(HttpExchange exchange, OAuthLinking.Result result) throws IOException {
    String message =
        text.render(
            result.locale(),
            result.outcome(),
            Map.of("provider", result.provider().displayName(), "account", result.account()));
    String escaped =
        message
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&#39;");
    byte[] body =
        ("<!doctype html><meta charset=\"utf-8\"><p>" + escaped + "</p>")
            .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
    exchange.sendResponseHeaders(200, body.length);
    exchange.getResponseBody().write(body);
  }
}
