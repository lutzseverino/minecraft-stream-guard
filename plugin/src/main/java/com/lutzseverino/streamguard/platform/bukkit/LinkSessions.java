package com.lutzseverino.streamguard.platform.bukkit;

import com.lutzseverino.streamguard.application.OAuthLinking;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.EventExecutor;

/** Authentication is independent of the join clock used for enforcement grace. */
public final class LinkSessions implements Listener, OAuthLinking.Sessions {
  private record Login(Player player, String identity) {}

  private final ConcurrentHashMap<UUID, Login> logins = new ConcurrentHashMap<>();
  private volatile Predicate<Player> authenticated = player -> false;
  private volatile BiConsumer<Player, BooleanSupplier> onLogin;
  private volatile Consumer<UUID> invalidate;
  private ClassLoader source;
  private boolean onlineJoin;

  public void register(
      ClassLoader authMe,
      boolean online,
      BiConsumer<Class<? extends Event>, EventExecutor> register,
      BiConsumer<Player, BooleanSupplier> onLogin,
      Consumer<UUID> invalidate,
      Consumer<String> error) {
    this.onLogin = onLogin;
    this.invalidate = invalidate;
    onlineJoin = authMe == null && online;
    if (source != authMe || (authMe == null && !online)) {
      logins.clear();
    }
    source = authMe;
    if (authMe == null) {
      authenticated = p -> online;
      if (!online) {
        error.accept("Account linking requires AuthMe or online mode.");
      }
      return;
    }
    try {
      var api = authMe.loadClass("fr.xephi.authme.api.v3.AuthMeApi");
      var instance = api.getMethod("getInstance").invoke(null);
      var check = api.getMethod("isAuthenticated", Player.class);
      if (instance == null || check.getReturnType() != boolean.class) {
        throw new IllegalStateException();
      }
      event(authMe, "LoginEvent", register, this::login);
      event(authMe, "LogoutEvent", register, this::quit);
      authenticated =
          p -> {
            try {
              return Boolean.TRUE.equals(check.invoke(instance, p));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
              return false;
            }
          };
    } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
      authenticated = p -> false;
      logins.clear();
      error.accept(
          "Could not resolve AuthMe login events or authentication API. Account linking requires authentication.");
    }
  }

  private static void event(
      ClassLoader loader,
      String name,
      BiConsumer<Class<? extends Event>, EventExecutor> register,
      Consumer<Player> action)
      throws ReflectiveOperationException {
    var type = loader.loadClass("fr.xephi.authme.events." + name).asSubclass(Event.class);
    var getter = type.getMethod("getPlayer");
    if (!Player.class.isAssignableFrom(getter.getReturnType())) {
      throw new NoSuchMethodException();
    }
    register.accept(
        type,
        (listener, event) -> {
          if (type.isInstance(event)) {
            try {
              action.accept((Player) getter.invoke(event));
            } catch (ReflectiveOperationException e) {
              throw new org.bukkit.event.EventException(e);
            }
          }
        });
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onJoin(PlayerJoinEvent event) {
    join(event.getPlayer());
  }

  boolean usesAuthMe() {
    return source != null;
  }

  void join(Player player) {
    if (onlineJoin) {
      login(player);
    }
  }

  private void login(Player player) {
    UUID id = player.getUniqueId();
    String identity = UUID.randomUUID().toString();
    logins.put(id, new Login(player, identity));
    onLogin.accept(player, () -> current(id).filter(identity::equals).isPresent());
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onQuit(PlayerQuitEvent event) {
    quit(event.getPlayer());
  }

  void quit(Player player) {
    UUID id = player.getUniqueId();
    logins.remove(id);
    invalidate.accept(id);
  }

  @Override
  public Optional<String> current(UUID id) {
    var login = logins.get(id);
    if (login == null) {
      return Optional.empty();
    }
    if (!authenticated.test(login.player())) {
      logins.remove(id, login);
      return Optional.empty();
    }
    return logins.get(id) == login ? Optional.of(login.identity()) : Optional.empty();
  }
}
