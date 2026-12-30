package com.lutzseverino.streamguard.infrastructure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.lutzseverino.streamguard.application.OAuthProvider;
import com.lutzseverino.streamguard.domain.StreamProviderId;
import com.lutzseverino.streamguard.infrastructure.OAuthProviders.Enrollment;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.logging.Logger;
import java.util.stream.Collectors;

final class OAuthClient implements OAuthProvider {
  private record Endpoints(
      String authorize, URI token, URI identity, URI revoke, Map<String, String> options) {}

  private static final Endpoints TWITCH =
      new Endpoints(
          "https://id.twitch.tv/oauth2/authorize",
          URI.create("https://id.twitch.tv/oauth2/token"),
          URI.create("https://id.twitch.tv/oauth2/validate"),
          URI.create("https://id.twitch.tv/oauth2/revoke"),
          Map.of("scope", "openid", "force_verify", "true"));
  private static final Endpoints YOUTUBE =
      new Endpoints(
          "https://accounts.google.com/o/oauth2/v2/auth",
          URI.create("https://oauth2.googleapis.com/token"),
          URI.create("https://www.googleapis.com/youtube/v3/channels?part=id,snippet&mine=true"),
          URI.create("https://oauth2.googleapis.com/revoke"),
          Map.of(
              "scope",
              "https://www.googleapis.com/auth/youtube.readonly",
              "access_type",
              "online",
              "prompt",
              "select_account consent",
              "include_granted_scopes",
              "false"));
  private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);

  interface Transport {
    HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException;
  }

  private final Endpoints endpoints;
  private final Enrollment enrollment;
  private final Transport transport;
  private final Logger logger;

  OAuthClient(StreamProviderId id, Enrollment enrollment, Logger logger, Transport transport) {
    this.endpoints = id.equals(StreamProviderId.TWITCH) ? TWITCH : YOUTUBE;
    this.enrollment = enrollment;
    this.logger = logger;
    this.transport = transport;
  }

  @Override
  public String authorize(String state, String challenge) {
    Map<String, String> parameters = new LinkedHashMap<>(endpoints.options());
    parameters.put("client_id", enrollment.clientId());
    parameters.put("redirect_uri", enrollment.redirectUri());
    parameters.put("response_type", "code");
    parameters.put("state", state);
    parameters.put("code_challenge", challenge);
    parameters.put("code_challenge_method", "S256");
    return endpoints.authorize() + "?" + form(parameters);
  }

  @Override
  public Grant exchange(String code, String verifier) {
    String token;
    try {
      String response =
          post(
              endpoints.token(),
              Map.of(
                  "client_id",
                  enrollment.clientId(),
                  "client_secret",
                  enrollment.clientSecret(),
                  "redirect_uri",
                  enrollment.redirectUri(),
                  "grant_type",
                  "authorization_code",
                  "code",
                  code,
                  "code_verifier",
                  verifier));
      token = required(JSON.fromJson(response, JsonObject.class), "access_token");
    } catch (RuntimeException failure) {
      throw unavailable();
    }
    return new Grant() {
      @Override
      public Optional<Account> account() {
        try {
          return lookup(token);
        } catch (RuntimeException failure) {
          throw unavailable();
        }
      }

      @Override
      public void close() {
        boolean interrupted = Thread.interrupted();
        try {
          post(
              endpoints.revoke(),
              endpoints == TWITCH
                  ? Map.of("client_id", enrollment.clientId(), "token", token)
                  : Map.of("token", token));
        } catch (RuntimeException failure) {
          logger.warning("OAuth token revocation failed.");
        } finally {
          if (interrupted) {
            Thread.currentThread().interrupt();
          }
        }
      }
    };
  }

  private Optional<Account> lookup(String token) {
    String auth = endpoints == TWITCH ? "OAuth " : "Bearer ";
    String response =
        send(request(endpoints.identity()).header("Authorization", auth + token).GET());
    JsonObject body = JSON.fromJson(response, JsonObject.class);
    if (endpoints == TWITCH) {
      if (!enrollment.clientId().equals(required(body, "client_id"))) {
        throw unavailable();
      }
      return Optional.of(new Account(required(body, "user_id"), required(body, "login")));
    }
    JsonArray items = body.getAsJsonArray("items");
    if (items.isEmpty()) {
      return Optional.empty();
    }
    JsonObject channel = items.get(0).getAsJsonObject();
    return Optional.of(
        new Account(
            required(channel, "id"), required(channel.getAsJsonObject("snippet"), "title")));
  }

  private static String required(JsonObject object, String field) {
    var value = object.getAsJsonPrimitive(field);
    if (!value.isString() || value.getAsString().isBlank()) {
      throw unavailable();
    }
    return value.getAsString();
  }

  private static String form(Map<String, String> fields) {
    return fields.entrySet().stream()
        .map(
            entry ->
                entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
  }

  private HttpRequest.Builder request(URI uri) {
    return HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT);
  }

  private String post(URI uri, Map<String, String> fields) {
    return send(
        request(uri)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form(fields))));
  }

  private String send(HttpRequest.Builder request) {
    try {
      var response = transport.send(request.build());
      if (response.statusCode() / 100 != 2) {
        throw unavailable();
      }
      return response.body();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw unavailable();
    } catch (IOException failure) {
      throw unavailable();
    }
  }

  private static IllegalStateException unavailable() {
    return new IllegalStateException("OAuth provider request failed");
  }
}
