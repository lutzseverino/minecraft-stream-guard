package com.lutzseverino.streamguard.platform.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.config.StreamGuardSettings.LiveFeed;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;

class BukkitLiveFeedServerTest {
  private final AtomicInteger tasks = new AtomicInteger();
  private final BukkitScheduler scheduler =
      (BukkitScheduler)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {BukkitScheduler.class},
              (p, m, a) -> {
                tasks.incrementAndGet();
                return null;
              });
  private final Server server =
      (Server)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {Server.class},
              (p, m, a) -> m.getName().equals("getScheduler") ? scheduler : List.of());
  private final Plugin plugin =
      (Plugin)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {Plugin.class},
              (p, m, a) -> m.getName().equals("getLogger") ? Logger.getAnonymousLogger() : server);
  private final HttpClient client = HttpClient.newHttpClient();

  private HttpRequest request(int port, String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
        .timeout(Duration.ofSeconds(4))
        .build();
  }

  @Test
  void independentRoutesAndRefreshTasks() throws Exception {
    for (boolean feed : List.of(false, true)) {
      for (boolean oauth : List.of(false, true)) {
        tasks.set(0);
        var listener =
            new BukkitLiveFeedServer(
                plugin, null, new LiveFeed(feed, "127.0.0.1", 0, "/api/live", 10, 60, List.of()));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
          boolean started =
              listener.start(
                  oauth
                      ? exchange -> {
                        try (exchange) {
                          if (Thread.currentThread().isDaemon()) entered.countDown();
                          try {
                            release.await(10, TimeUnit.SECONDS);
                          } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                          }
                          exchange.sendResponseHeaders(204, -1);
                        }
                      }
                      : null);
          assertEquals(feed || oauth, started);
          assertEquals(feed ? 2 : 0, tasks.get());
          if (!started) continue;
          var callback =
              client.sendAsync(
                  request(listener.port(), "/oauth/twitch/callback"),
                  HttpResponse.BodyHandlers.ofString());
          if (oauth) assertTrue(entered.await(3, TimeUnit.SECONDS));
          var response =
              client.send(
                  request(listener.port(), "/api/live"), HttpResponse.BodyHandlers.ofString());
          assertEquals(feed ? 200 : 404, response.statusCode());
          if (feed) assertEquals("{\"streamers\":[]}", response.body());
          release.countDown();
          assertEquals(oauth ? 204 : 404, callback.get().statusCode());
        } finally {
          release.countDown();
          listener.stop();
        }
      }
    }
  }
}
