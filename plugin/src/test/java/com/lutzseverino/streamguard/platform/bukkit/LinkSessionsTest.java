package com.lutzseverino.streamguard.platform.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fr.xephi.authme.api.v3.AuthMeApi;
import fr.xephi.authme.events.LoginEvent;
import fr.xephi.authme.events.LogoutEvent;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.EventExecutor;
import org.junit.jupiter.api.Test;

class LinkSessionsTest {
  private final UUID id = UUID.randomUUID();
  private final Player player =
      (Player)
          Proxy.newProxyInstance(
              Player.class.getClassLoader(), new Class<?>[] {Player.class}, (p, m, a) -> id);
  private final LinkSessions sessions = new LinkSessions();
  private final HashMap<Class<? extends Event>, EventExecutor> events = new HashMap<>();
  private final ArrayList<String> errors = new ArrayList<>();
  private final ArrayList<UUID> invalidated = new ArrayList<>();

  private void wire(ClassLoader auth, boolean online) {
    sessions.register(auth, online, events::put, (p, current) -> {}, invalidated::add, errors::add);
  }

  private void fire(Event event) throws Exception {
    events.get(event.getClass()).execute(sessions, event);
  }

  @Test
  void authMeSessionFollowsLoginNotJoinAndSurvivesRewiring() throws Exception {
    var loader = getClass().getClassLoader();
    wire(loader, true);
    AuthMeApi.getInstance().authenticated = player;
    sessions.join(player);
    assertTrue(sessions.current(id).isEmpty());
    fire(new LoginEvent(player));
    var first = sessions.current(id).orElseThrow();
    events.clear();
    wire(loader, true);
    assertEquals(first, sessions.current(id).orElseThrow());
    fire(new LogoutEvent(player));
    assertTrue(sessions.current(id).isEmpty());
    assertEquals(id, invalidated.get(0));
    fire(new LoginEvent(player));
    assertNotEquals(first, sessions.current(id).orElseThrow());
    AuthMeApi.getInstance().authenticated = null;
    assertTrue(sessions.current(id).isEmpty());
    AuthMeApi.getInstance().authenticated = player;
    assertTrue(sessions.current(id).isEmpty());
    fire(new LoginEvent(player));
    sessions.quit(player);
    assertTrue(sessions.current(id).isEmpty());
    assertEquals(2, invalidated.size());
    assertTrue(errors.isEmpty());
  }

  @Test
  void serverAuthenticationAndMissingApi() {
    wire(null, true);
    sessions.join(player);
    var first = sessions.current(id).orElseThrow();
    wire(null, true);
    assertEquals(first, sessions.current(id).orElseThrow());
    sessions.quit(player);
    assertTrue(sessions.current(id).isEmpty());
    sessions.join(player);
    assertNotEquals(first, sessions.current(id).orElseThrow());
    wire(ClassLoader.getPlatformClassLoader(), true);
    sessions.join(player);
    assertTrue(sessions.current(id).isEmpty());
    assertEquals(1, errors.size());
    wire(null, false);
    sessions.join(player);
    sessions.join(player);
    assertTrue(sessions.current(id).isEmpty());
    assertEquals(2, errors.size());
  }
}
