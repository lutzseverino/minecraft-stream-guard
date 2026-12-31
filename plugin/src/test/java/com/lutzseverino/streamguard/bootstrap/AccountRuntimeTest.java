package com.lutzseverino.streamguard.bootstrap;

import static com.lutzseverino.streamguard.domain.StreamProviderId.TWITCH;
import static com.lutzseverino.streamguard.domain.StreamProviderId.YOUTUBE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.application.AccessService;
import com.lutzseverino.streamguard.application.BypassService;
import com.lutzseverino.streamguard.application.InMemoryRepository;
import com.lutzseverino.streamguard.application.LiveFeedPlayer;
import com.lutzseverino.streamguard.application.LiveFeedService;
import com.lutzseverino.streamguard.application.LiveStreamMetadata;
import com.lutzseverino.streamguard.application.OAuthLinking;
import com.lutzseverino.streamguard.application.OAuthProvider;
import com.lutzseverino.streamguard.application.SessionRegistry;
import com.lutzseverino.streamguard.application.StreamProviderRegistration;
import com.lutzseverino.streamguard.application.StreamProviderRegistry;
import com.lutzseverino.streamguard.application.StreamService;
import com.lutzseverino.streamguard.application.StreamVerificationTarget;
import com.lutzseverino.streamguard.application.VerificationResult;
import com.lutzseverino.streamguard.config.SettingsReader;
import com.lutzseverino.streamguard.config.StreamGuardSettings.LiveFeed;
import com.lutzseverino.streamguard.domain.AccessDecision;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.GateState;
import com.lutzseverino.streamguard.domain.GuardedAction;
import com.lutzseverino.streamguard.domain.StreamGuardPolicy;
import com.lutzseverino.streamguard.i18n.MessageService;
import com.lutzseverino.streamguard.infrastructure.JsonVerifiedAccountStore;
import com.lutzseverino.streamguard.platform.bukkit.BlockedRecipes;
import com.lutzseverino.streamguard.platform.bukkit.BukkitAccounts;
import com.lutzseverino.streamguard.platform.bukkit.BukkitLiveFeedServer;
import com.lutzseverino.streamguard.platform.bukkit.BukkitMessages;
import com.lutzseverino.streamguard.platform.bukkit.BukkitOnboardingFlow;
import com.lutzseverino.streamguard.platform.bukkit.BukkitSettingsReader;
import com.lutzseverino.streamguard.platform.bukkit.BukkitStreamVerificationRunner;
import com.lutzseverino.streamguard.platform.bukkit.LinkSessions;
import com.lutzseverino.streamguard.platform.bukkit.StreamCommand;
import com.lutzseverino.streamguard.platform.bukkit.StreamGuardAdminCommand;
import com.lutzseverino.streamguard.platform.bukkit.StreamGuardListener;
import com.lutzseverino.streamguard.platform.bukkit.TestInventoryView;
import fr.xephi.authme.api.v3.AuthMeApi;
import fr.xephi.authme.events.LoginEvent;
import fr.xephi.authme.events.LogoutEvent;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.Statistic;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventException;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRecipeBookClickEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

@SuppressWarnings("deprecation")
class AccountRuntimeTest {
  // Bukkit copies a recipe's result through the server's item factory.
  static {
    var items =
        Proxy.newProxyInstance(
            AccountRuntimeTest.class.getClassLoader(),
            new Class<?>[] {ItemFactory.class},
            (p, m, a) -> m.getName().equals("getItemMeta") ? null : true);
    Bukkit.setServer(
        (Server)
            Proxy.newProxyInstance(
                AccountRuntimeTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (p, m, a) ->
                    switch (m.getName()) {
                      case "getItemFactory" -> items;
                      case "createInventory" ->
                          Proxy.newProxyInstance(
                              Inventory.class.getClassLoader(),
                              new Class<?>[] {Inventory.class},
                              (inventory, method, args) ->
                                  switch (method.getName()) {
                                    case "setItem" -> null;
                                    case "getHolder" -> a[0];
                                    case "getSize" -> a[1];
                                    default -> throw new AssertionError(method);
                                  });
                      case "getLogger" -> Logger.getLogger("Bukkit");
                      case "getName", "getVersion", "getBukkitVersion" -> "test";
                      default -> throw new AssertionError(m);
                    }));
  }

  @TempDir Path temp;
  private final Clock clock = Clock.fixed(Instant.parse("2026-06-26T12:00:00Z"), ZoneOffset.UTC);
  private final SessionRegistry sessions = new SessionRegistry(clock);
  private final InMemoryRepository players = new InMemoryRepository(Map.of());
  private final UUID owner = UUID.randomUUID();
  private final UUID guest = UUID.randomUUID();
  private final UUID operator = UUID.randomUUID();
  private final AccountId account = new AccountId(TWITCH, "stable");
  private final Map<UUID, Locale> locales = new HashMap<>();
  private final List<String> kickMessages = new ArrayList<>();
  private final List<String> ownerChat = new ArrayList<>();
  private final List<String> chat = new ArrayList<>();
  private final List<Runnable> main = new CopyOnWriteArrayList<>();
  private final List<String> errors = new ArrayList<>();
  private final Logger logger =
      new Logger("test", null) {
        @Override
        public void severe(String message) {
          errors.add(message);
        }
      };
  private int checks;
  private final StreamProviderRegistry registry =
      new StreamProviderRegistry(
          List.of(
              StreamProviderRegistration.of(
                  TWITCH,
                  link -> {
                    checks++;
                    return VerificationResult.live(TWITCH, "live");
                  })));
  private final Player.Spigot bridge =
      new Player.Spigot() {
        @Override
        public void sendMessage(BaseComponent... parts) {
          assertEquals(ClickEvent.Action.OPEN_URL, parts[0].getClickEvent().getAction());
          url = parts[0].getClickEvent().getValue();
          chat.add(BaseComponent.toPlainText(parts));
        }
      };
  private final BukkitScheduler scheduler =
      (BukkitScheduler)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {BukkitScheduler.class},
              (p, method, args) -> {
                if (method.getName().equals("runTask")) ((Runnable) args[1]).run();
                return null;
              });
  private final Server server =
      (Server)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {Server.class},
              (p, m, a) ->
                  switch (m.getName()) {
                    case "getScheduler" -> scheduler;
                    case "getOfflinePlayer" ->
                        player(
                            switch ((String) a[0]) {
                              case "guest" -> guest;
                              case "unknown" -> UUID.randomUUID();
                              default -> owner;
                            });
                    case "getPlayerExact" -> "owner".equals(a[0]) ? player(owner) : null;
                    case "getOnlinePlayers" -> List.of(player(owner));
                    default -> throw new AssertionError(m);
                  });

  private int playedTicks;
  private int statisticReads;

  private Player player(UUID id) {
    return (Player) sender(id);
  }

  private CommandSender sender(UUID id) {
    return (CommandSender)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {id == null ? CommandSender.class : Player.class},
            (p, m, a) ->
                switch (m.getName()) {
                  case "getUniqueId" -> id;
                  case "getPlayer" -> owner.equals(id) ? p : null;
                  case "getStatistic" -> {
                    assertEquals(Statistic.PLAY_ONE_MINUTE, a[0]);
                    statisticReads++;
                    yield playedTicks;
                  }
                  case "isOp" -> operator.equals(id);
                  case "kickPlayer" -> {
                    kicked.add(id);
                    kickMessages.add((String) a[0]);
                    yield null;
                  }
                  case "closeInventory" -> null;
                  case "openInventory" -> {
                    assertTrue(((Inventory) a[0]).getHolder() != null);
                    pickers++;
                    yield null;
                  }
                  case "getOpenInventory" -> openWindow;
                  case "getName" -> "owner";
                  case "isOnline" -> online;
                  case "hasPlayedBefore" -> Set.of(owner, guest, operator).contains(id);
                  case "getServer" -> server;
                  case "spigot" -> bridge;
                  case "getLocale" ->
                      locales
                          .getOrDefault(id, Locale.forLanguageTag("ca-ES"))
                          .toString()
                          .toLowerCase(Locale.ROOT);
                  case "hasPermission" ->
                      (id == null || operator.equals(id))
                          && Set.of(
                                  "streamguard.admin",
                                  "streamguard.status.others",
                                  "streamguard.bypass")
                              .contains(a[0]);
                  case "sendMessage" -> {
                    if (owner.equals(id)) ownerChat.add((String) a[0]);
                    chat.add((String) a[0]);
                    yield null;
                  }
                  default -> throw new AssertionError(m);
                });
  }

  private record Smelting(String name) implements Recipe {
    @Override
    public ItemStack getResult() {
      return null;
    }
  }

  private final ItemStack item = new ItemStack(Material.STONE);
  private final BlockedRecipes blockedRecipes =
      new BlockedRecipes(
          new ShapelessRecipe(NamespacedKey.minecraft("blocked"), item),
          List.of(new Smelting("blocked")));
  private TestInventoryView openWindow;
  private String url;
  private boolean loggedIn = true;
  private Runnable duringExchange = () -> {};
  private final OAuthProvider fake =
      new OAuthProvider() {
        public String authorize(String state, String challenge) {
          return state;
        }

        public Grant exchange(String code, String verifier) {
          duringExchange.run();
          return new Grant() {
            public Optional<Account> account() {
              return Optional.of(new Account("stable", "<red>Title</red>"));
            }

            public void close() {
              revoked.countDown();
            }
          };
        }
      };
  private OAuthLinking.Sessions logins = id -> loggedIn ? Optional.of("session") : Optional.empty();
  private AccountRuntime runtime;
  private Plugin plugin;
  private final CountDownLatch revoked = new CountDownLatch(1);
  private final HttpClient browser = HttpClient.newHttpClient();
  private BukkitLiveFeedServer http;
  private BukkitOnboardingFlow onboarding;

  @AfterEach
  void stop() {
    if (runtime != null) runtime.stop();
  }

  private StreamService streams;
  private AccessService access;
  private StreamCommand command;
  private StreamGuardAdminCommand admin;
  private BukkitMessages messages;
  private Path directory;

  private record Config(boolean enabled, String origin, String file, boolean strict)
      implements SettingsReader {
    Config(boolean enabled, String origin, String file) {
      this(enabled, origin, file, false);
    }

    public String string(String path, String fallback) {
      return switch (path) {
        case "oauth.origin" -> origin;
        case "oauth.cookie-name" -> "__Host-link";
        case "oauth.enrollment-file" -> file;
        default -> fallback;
      };
    }

    public boolean bool(String path, boolean fallback) {
      return switch (path) {
        case "oauth.enabled" -> enabled;
        case "enforcement.unlinked.kick-on-join", "enforcement.not-live.kick-on-join" -> strict;
        case "enforcement.unlinked.allow-commands" -> !strict;
        default -> fallback;
      };
    }

    public int integer(String path, int fallback) {
      return strict && path.endsWith("kick-delay-seconds") ? 7 : fallback;
    }

    public List<String> stringList(String path) {
      return "commands.safe-while-unverified".equals(path)
          ? List.of("login", "register")
          : List.of();
    }

    public Set<String> keys(String path) {
      return Set.of();
    }
  }

  private AccountRuntime open(SettingsReader config) {
    return AccountRuntime.open(config, directory, logins, clock, logger);
  }

  @BeforeEach
  void setup() throws Exception {
    directory = Files.createDirectory(temp.resolve("plugin"));
    String file = Files.writeString(temp.resolve("enrollment"), "{}").toString();
    messages = new BukkitMessages(new MessageService(directory.toFile(), "es_ES", "en_US"));
    var loaded = open(new Config(true, "https://example.test", file));
    wire(
        new AccountRuntime(
            loaded.settings, loaded.ledger, Map.of(TWITCH, fake, YOUTUBE, fake), logins));
  }

  private void wire(AccountRuntime active) {
    runtime = active;
    var settings = runtime.settings;
    var effective = runtime.access(players);
    access =
        new AccessService(
            effective,
            sessions,
            new StreamGuardPolicy(
                settings.enforcement().guardedActions(),
                settings.enforcement().gracePeriod(),
                settings.enforcement().firstTimeGrace(),
                settings.verification().maximumStatusAge()),
            clock);
    streams = new StreamService(effective, registry, registry, clock);
    plugin =
        (Plugin)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {Plugin.class},
                (p, m, a) -> m.getName().equals("getServer") ? server : logger);
    http =
        new BukkitLiveFeedServer(
            plugin, null, new LiveFeed(false, "127.0.0.1", 0, "/api/live", 10, 60, List.of()));
    var accounts =
        runtime.start(
            http,
            clock,
            BukkitAccounts.notifications(
                messages,
                main::add,
                this::player,
                p -> streams.verify(p.getUniqueId(), p.getName())),
            messages,
            registry);
    onboarding =
        new BukkitOnboardingFlow(
            plugin, streams, registry, null, messages, settings.onboarding(), accounts);
    command =
        new StreamCommand(
            streams,
            registry,
            onboarding,
            new BukkitStreamVerificationRunner(null, streams, messages),
            messages,
            accounts);
    admin =
        new StreamGuardAdminCommand(
            new BypassService(players, clock), streams, messages, settings, null, accounts);
  }

  private void runPlayer(UUID id, String... args) {
    command.onCommand(player(id), null, "stream", args);
  }

  private void runAdmin(UUID id, String... args) {
    admin.onCommand(sender(id), null, "streamguard", args);
  }

  private void said(String text) {
    assertTrue(chat.stream().anyMatch(line -> line.contains(text)), chat.toString());
    chat.clear();
  }

  private HttpRequest.Builder request(String path) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.port() + path))
        .timeout(Duration.ofSeconds(5));
  }

  private HttpRequest callback() throws Exception {
    var confirmation =
        browser.send(
            request(url.substring("https://example.test".length())).build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, confirmation.statusCode());
    assertTrue(
        confirmation
            .body()
            .contains("Vincularàs el teu compte de Twitch al jugador de Minecraft owner."));
    String proof = confirmation.body().split("name=\"proof\" value=\"")[1].split("\"")[0];
    var start =
        browser.send(
            request("/oauth/twitch/start")
                .header(
                    "Cookie",
                    confirmation.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0])
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("proof=" + proof))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(303, start.statusCode());
    String state = start.headers().firstValue("Location").orElseThrow();
    String cookie = start.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    return request("/oauth/twitch/callback?state=" + state + "&code=proof")
        .header("Cookie", cookie)
        .build();
  }

  private String finish() throws Exception {
    return browser.send(callback(), HttpResponse.BodyHandlers.ofString()).body();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void gatedPlayerCanUseOnlyTheProviderPickerAfterGrace(boolean ownership) {
    if (!ownership) {
      runtime.stop();
      wire(open(new Config(false, "", "")));
    }
    Player player = player(owner);
    sessions.playerJoined(owner);
    var policy =
        new StreamGuardPolicy(
            EnumSet.of(GuardedAction.CONTAINER_OPEN, GuardedAction.INVENTORY_CLICK),
            Duration.ofMinutes(2));
    var afterGrace =
        new AccessService(
            runtime.access(players), sessions, policy, Clock.offset(clock, Duration.ofMinutes(3)));
    var listener = entryGuard(afterGrace);

    var picker = TestInventoryView.picker(player, 11);
    var openPicker = new InventoryOpenEvent(picker);
    listener.onInventoryOpen(openPicker);
    assertFalse(openPicker.isCancelled());
    var choice = picker.click(11);
    listener.onInventoryClick(choice);
    assertFalse(choice.isCancelled());
    if (ownership) {
      onboarding.onInventoryClick(choice);
      assertTrue(choice.isCancelled());
      assertTrue(url.startsWith("https://example.test/oauth/twitch/start?attempt="));
    }

    var chest = TestInventoryView.chest(player);
    var openChest = new InventoryOpenEvent(chest);
    listener.onInventoryOpen(openChest);
    assertTrue(openChest.isCancelled());
    var chestClick = chest.click(11);
    listener.onInventoryClick(chestClick);
    assertTrue(chestClick.isCancelled());
    var personalClick = TestInventoryView.personal(player).click(11);
    listener.onInventoryClick(personalClick);
    assertTrue(personalClick.isCancelled());
  }

  @ParameterizedTest
  @EnumSource(
      value = GuardedAction.class,
      names = {"CONTAINER_OPEN", "VILLAGER_TRADING", "INVENTORY_CLICK"})
  void windowOpenedDuringGraceStopsMovingItemsAfterIt(GuardedAction guarded) {
    Player player = player(owner);
    sessions.playerJoined(owner);
    var policy = new StreamGuardPolicy(EnumSet.of(guarded), Duration.ofMinutes(2));
    var duringGrace = guardAfterJoin(policy, Duration.ofMinutes(1));
    var afterGrace = guardAfterJoin(policy, Duration.ofMinutes(3));
    boolean clicks = guarded == GuardedAction.INVENTORY_CLICK;

    var chest = TestInventoryView.chest(player);
    var merchant = TestInventoryView.merchant(player);
    var personal = TestInventoryView.personal(player);
    for (var window : List.of(chest, merchant, personal)) {
      assertItemMoves(duringGrace, window, true);
    }
    assertItemMoves(afterGrace, chest, !clicks && guarded != GuardedAction.CONTAINER_OPEN);
    assertItemMoves(afterGrace, merchant, !clicks && guarded != GuardedAction.VILLAGER_TRADING);
    assertItemMoves(afterGrace, personal, !clicks);
    assertItemMoves(afterGrace, TestInventoryView.picker(player, 11), true);
  }

  private StreamGuardListener guardAfterJoin(StreamGuardPolicy policy, Duration sinceJoin) {
    var service =
        new AccessService(
            runtime.access(players), sessions, policy, Clock.offset(clock, sinceJoin));
    return entryGuard(service);
  }

  private void assertItemMoves(
      StreamGuardListener guard, TestInventoryView window, boolean allowed) {
    chat.clear();
    var click = window.click(11);
    guard.onInventoryClick(click);
    var drag = window.drag();
    guard.onInventoryDrag(drag);
    openWindow = window;
    var crafting = new ShapelessRecipe(NamespacedKey.minecraft("stick"), item);
    for (Recipe picked : List.of(crafting, new Smelting("picked"))) {
      var pick = new PlayerRecipeBookClickEvent(window.getPlayer(), picked, true);
      guard.onRecipeBookClick(pick);
      var blocked = picked == crafting ? blockedRecipes.crafting() : new Smelting("blocked");
      assertEquals(allowed ? picked : blocked, pick.getRecipe());
    }
    var book = new PlayerTakeLecternBookEvent(window.getPlayer(), null);
    guard.onTakeLecternBook(book);
    for (Cancellable move : List.of(click, drag, book)) {
      assertEquals(allowed, !move.isCancelled(), move.getClass().getSimpleName());
    }
    if (allowed) assertTrue(chat.isEmpty());
  }

  @Test
  void successfulBypassNotifiesOnlyAnOnlineRecipient() {
    locales.put(operator, Locale.US);
    runAdmin(operator, "bypass", "grant", "owner", "5h");
    assertTrue(ownerChat.isEmpty());
    runAdmin(operator, "bypass", "grant", "owner", "20m");
    assertEquals(1, ownerChat.size());
    assertTrue(ownerChat.get(0).contains("pots jugar sense emetre"), ownerChat.toString());
    assertEquals(GateState.BYPASSED, access.gateState(owner, "owner", false));
    chat.clear();
    runAdmin(operator, "bypass", "grant", "guest");
    assertEquals(1, chat.size());
    said("Bypass granted");
    assertEquals(GateState.BYPASSED, access.gateState(guest, "guest", false));
  }

  @Test
  void commandsFollowTheCurrentClientAndConsoleUsesTheServerDefault() {
    runtime.stop();
    wire(open(new Config(false, "", "")));
    runPlayer(owner, "status");
    said("Encara no tens");
    runPlayer(owner, "cancel");
    said("No tens cap vinculació");
    streams.link(owner, "owner", TWITCH, "channel");
    runPlayer(owner, "status");
    assertFalse(chat.get(0).contains("Stream link changed"));
    said("El teu compte està vinculat");
    locales.put(owner, Locale.US);
    runPlayer(owner, "status");
    said("Your account is linked");
    locales.put(owner, Locale.FRENCH);
    runPlayer(owner, "status");
    said("Tu cuenta está vinculada");
    runAdmin(null, "bypass", "grant", "guest");
    said("Bypass concedido");
    command.onCommand(sender(null), null, "stream", new String[0]);
    said("Solo los jugadores");
  }

  @Test
  void setupPromptAndRetryUseCurrentLanguageAndKeepConfiguredHints() {
    var config = new YamlConfiguration();
    String path = "onboarding.provider-picker.providers.twitch.";
    config.set(path + "slot", 11);
    runtime.stop();
    wire(open(new BukkitSettingsReader(config)));
    var player = player(owner);
    onboarding.onInventoryClick(TestInventoryView.picker(player, 11).click(11));
    said("el teu nom d’usuari");
    locales.put(owner, Locale.US);
    onboarding.onChatInput(new AsyncPlayerChatEvent(false, player, " ", Set.of()));
    said("channel name");

    runtime.stop();
    config.set(path + "input-hint", "Custom hint");
    wire(open(new BukkitSettingsReader(config)));
    onboarding.onInventoryClick(TestInventoryView.picker(player, 11).click(11));
    said("Custom hint");
  }

  @Test
  void kickUsesTheLanguageAtRemoval() {
    var player = player(guest);
    locales.put(guest, Locale.US);
    join(player, false);
    said("You need to be live");
    locales.put(guest, Locale.forLanguageTag("val-ES"));
    kicks.get(0).run();
    assertTrue(kickMessages.get(0).contains("Vincula el teu compte"));
  }

  @Test
  void repeatedDenialsStayBlockedButOnlyRemindEachPlayerOnce() {
    runtime.ledger.link(owner, account, "channel");
    var time = new AtomicLong();
    var guard =
        new StreamGuardListener(
            access,
            sessions,
            auth,
            messages,
            runtime.settings,
            null,
            null,
            onboarding::openOnEntry,
            time::get);
    for (UUID id : List.of(owner, guest)) {
      var chest = TestInventoryView.chest(player(id));
      for (int i = 0; i < 3; i++) {
        var open = new InventoryOpenEvent(chest);
        guard.onInventoryOpen(open);
        assertTrue(open.isCancelled());
        var click = chest.click(11);
        guard.onInventoryClick(click);
        assertTrue(click.isCancelled());
      }
      assertEquals(1, chat.size());
      assertTrue(chat.get(0).contains("Per interactuar amb el món"), chat.toString());
      said(id.equals(owner) ? "/stream verify" : "/stream setup");
    }
    var chest = TestInventoryView.chest(player(guest));
    time.set(TimeUnit.SECONDS.toNanos(2));
    guard.onInventoryOpen(new InventoryOpenEvent(chest));
    assertTrue(chat.isEmpty());
    time.set(TimeUnit.SECONDS.toNanos(3));
    guard.onInventoryOpen(new InventoryOpenEvent(chest));
    said("/stream setup");
  }

  @Test
  void setupStartsTheSameFlowAndNewLinkSupersedesIt() throws Exception {
    onboarding.onInventoryClick(TestInventoryView.picker(player(owner), 11).click(11));
    said("Obre aquest enllaç");
    var previous = callback();
    runPlayer(owner, "link", "twitch");
    assertTrue(
        browser
            .send(previous, HttpResponse.BodyHandlers.ofString())
            .body()
            .contains("This link is invalid."));
    assertTrue(runtime.ledger.eligible(owner).isEmpty());
    assertTrue(
        finish().contains("S&#39;ha vinculat el compte de Twitch al jugador de Minecraft owner."));
  }

  @Test
  void linkToEligibilityAndSelfRevocation() throws Exception {
    sessions.playerJoined(owner);
    assertEquals(
        List.of("twitch"),
        command.onTabComplete(player(owner), null, "stream", new String[] {"link", ""}));
    loggedIn = false;
    runPlayer(owner, "link", "twitch");
    said("inicia la sessió");
    loggedIn = true;
    runPlayer(owner, "link", "youtube");
    said("no pots vincular");
    runPlayer(owner, "link", "twitch", "untrusted");
    assertTrue(url.startsWith("https://example.test/oauth/twitch/start?attempt="));
    said("Obre aquest enllaç");
    assertTrue(runtime.ledger.eligible(owner).isEmpty());
    assertTrue(
        finish().contains("S&#39;ha vinculat el compte de Twitch al jugador de Minecraft owner."));
    assertEquals(account, runtime.ledger.eligible(owner).get(0).id());
    assertEquals(GateState.NOT_LIVE, access.gateState(owner, "owner", false));
    assertTrue(chat.isEmpty());
    locales.put(owner, Locale.US);
    main.remove(0).run();
    assertTrue(chat.get(0).contains("verified streaming account"));
    said("<red>Title</red>");
    locales.remove(owner);
    assertEquals(GateState.VERIFIED, access.gateState(owner, "owner", false));
    runPlayer(owner, "status");
    said("El teu compte verificat");
    runPlayer(guest, "link", "twitch");
    assertTrue(
        finish()
            .contains(
                "No s&#39;ha pogut vincular el compte de Twitch al jugador de Minecraft owner."));
    main.remove(0).run();
    said("altre jugador");
    loggedIn = false;
    runPlayer(owner, "unlink", "twitch");
    said("inicia la sessió");
    assertFalse(runtime.ledger.eligible(owner).isEmpty());
    loggedIn = true;
    runPlayer(owner, "unlink", "twitch");
    assertTrue(runtime.ledger.eligible(owner).isEmpty());
    runPlayer(owner, "verify");
    said("Encara no tens");
    assertEquals(GateState.BYPASSED, access.gateState(owner, "owner", false));
  }

  @Test
  void adminCommandsRequirePermissionKnownPlayersAndActualOwnership() {
    runAdmin(operator, "share", "add", "twitch", "owner", "guest");
    said("propietari");
    runtime.ledger.link(owner, account, "channel");
    runAdmin(owner, "share", "add", "twitch", "owner", "guest");
    said("No tens permís");
    runAdmin(operator, "share", "add", "twitch", "owner", "unknown");
    said("No coneixem");
    assertTrue(runtime.ledger.grants(account).isEmpty());
    runAdmin(operator, "share", "add", "twitch", "owner", "guest");
    assertEquals(operator, runtime.ledger.grants(account).get(0).grantedBy());
    runPlayer(guest, "status");
    said("Compartit amb tu");
    runAdmin(operator, "share", "add", "twitch", "guest", operator.toString());
    said("propietari");
    runAdmin(operator, "share", "remove", "twitch", owner.toString(), guest.toString());
    assertTrue(runtime.ledger.eligible(guest).isEmpty());
    runAdmin(null, "share", "add", "twitch", "owner", "guest");
    assertNull(runtime.ledger.grants(account).get(0).grantedBy());
    runAdmin(owner, "unlink", "owner", "twitch");
    assertFalse(runtime.ledger.eligible(owner).isEmpty());
    runAdmin(operator, "unlink", "owner", "twitch");
    assertTrue(runtime.ledger.eligible(owner).isEmpty());
    assertTrue(runtime.ledger.eligible(guest).isEmpty());
    assertEquals(
        List.of("add", "remove"),
        admin.onTabComplete(player(operator), null, "streamguard", new String[] {"share", ""}));
    assertTrue(
        admin
            .onTabComplete(player(owner), null, "streamguard", new String[] {"share", ""})
            .isEmpty());
  }

  @Test
  void badConfigurationDoesNotRestoreNominations() {
    runtime.stop();
    wire(open(new Config(false, "", "")));
    assertFalse(
        command.onTabComplete(player(owner), null, "stream", new String[] {""}).contains("unlink"));
    assertFalse(
        admin
            .onTabComplete(player(operator), null, "streamguard", new String[] {""})
            .contains("share"));
    streams.link(owner, "owner", TWITCH, "public");
    streams.verify(owner, "owner");
    assertEquals(GateState.VERIFIED, access.gateState(owner, "owner", false));
    for (String origin : List.of("secret", "https://example.test")) {
      wire(open(new Config(true, origin, "private-path")));
      assertEquals(GateState.UNLINKED, access.gateState(owner, "owner", false));
      runPlayer(owner, "link", "twitch", "public");
      said("no pots vincular");
      runtime.stop();
    }
    assertEquals(List.of("Invalid oauth.origin", "Invalid oauth.enrollment-file"), errors);
  }

  @Test
  void reloadDuringExchangeCannotWriteToReopenedDirectory() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new java.util.concurrent.CompletableFuture<Void>();
    duringExchange =
        () -> {
          entered.countDown();
          release.orTimeout(10, TimeUnit.SECONDS).join();
        };
    runPlayer(owner, "link", "twitch");
    var response = browser.sendAsync(callback(), HttpResponse.BodyHandlers.ofString());
    try {
      assertTrue(entered.await(3, TimeUnit.SECONDS));
      runtime.stop();
      wire(
          open(
              new Config(true, "https://example.test", runtime.settings.oauth().enrollmentFile())));
    } finally {
      release.complete(null);
    }
    assertTrue(revoked.await(3, TimeUnit.SECONDS));
    response.handle((value, stopped) -> null).join();
    assertTrue(runtime.ledger.eligible(owner).isEmpty());
    assertFalse(Files.exists(directory.resolve("verified-accounts.json")));
    assertTrue(main.isEmpty());
  }

  @Test
  void failedSaveAndNotificationRaces() throws Exception {
    runtime.ledger.close();
    runPlayer(owner, "link", "twitch");
    assertTrue(
        finish()
            .contains(
                "No s&#39;ha pogut vincular el compte de Twitch al jugador de Minecraft owner."));
    main.remove(0).run();
    said("No hem pogut desar");
    var result =
        new OAuthLinking.Result("en_US", OAuthLinking.Outcome.LINKED, TWITCH, "channel", "owner");
    BukkitAccounts.notifications(
            messages,
            Runnable::run,
            id -> null,
            p -> {
              throw new AssertionError();
            })
        .completed(owner, result);
    BukkitAccounts.notifications(
            messages,
            r -> {
              throw new IllegalPluginAccessException("disabled");
            },
            this::player,
            p -> {
              throw new AssertionError();
            })
        .completed(owner, result);
  }

  @Test
  void usageAndCompletionsIncludeOwnershipCommands() {
    runAdmin(operator, "share", "bad");
    said("share add/remove");
    runPlayer(owner, "unlink");
    said("unlink");
    assertTrue(
        command.onTabComplete(player(owner), null, "stream", new String[] {""}).contains("unlink"));
    assertEquals(
        List.of("twitch", "youtube"),
        command.onTabComplete(player(owner), null, "stream", new String[] {"unlink", ""}));
    assertEquals(
        List.of("twitch", "youtube"),
        admin.onTabComplete(
            player(operator), null, "streamguard", new String[] {"share", "add", ""}));
    assertEquals(
        List.of("owner"),
        admin.onTabComplete(player(operator), null, "streamguard", new String[] {"unlink", ""}));
  }

  @Test
  void noEnrollmentHidesEvenAWorkingLiveProvider() {
    runtime.stop();
    wire(open(new Config(true, "https://example.test", runtime.settings.oauth().enrollmentFile())));
    assertTrue(
        command.onTabComplete(player(owner), null, "stream", new String[] {"link", ""}).isEmpty());
    runPlayer(owner, "link", "twitch");
    said("no pots vincular");
    runPlayer(owner, "setup");
    said("no pots vincular");
  }

  @Test
  void logoutHidesStoredLiveStatusFromPlayerButNotOperator() {
    runtime.ledger.link(owner, account, "channel");
    streams.verify(owner, "owner");
    loggedIn = false;
    sessions.playerJoined(owner);
    assertEquals(GateState.UNLINKED, access.gateState(owner, "owner", true));
    runPlayer(owner, "status");
    said("Encara no tens");
    runPlayer(owner, "verify");
    said("Encara no tens");
    runAdmin(operator, "status", "owner");
    said("en directe");
    sessions.playerLeft(owner);
    runAdmin(operator, "status", "owner");
    said("en directe");
  }

  @Test
  void logoutDuringMetadataLookupStopsPublication() {
    runtime.ledger.link(owner, account, "channel");
    streams.verify(owner, "owner");
    var feed =
        new LiveFeedService(
            runtime.access(players),
            link -> {
              loggedIn = false;
              return Optional.of(new LiveStreamMetadata("channel", null, null, null, null, null));
            },
            clock,
            Duration.ofMinutes(3));
    assertTrue(feed.snapshot(List.of(new LiveFeedPlayer(owner, "owner"))).streamers().isEmpty());
    assertFalse(loggedIn);
  }

  @Test
  void onlyAuthenticatedPlayersReceiveAndUseRevocationAllowance() throws Exception {
    sessions.playerJoined(owner);
    runtime.ledger.link(owner, account, "channel");
    streams.verify(owner, "owner");
    loggedIn = false;
    runtime.ledger.invalidate(account);
    assertTrue(new JsonVerifiedAccountStore(directory).load().deadlines().isEmpty());
    loggedIn = true;
    runtime.ledger.link(owner, account, "channel");
    streams.verify(owner, "owner");
    runtime.ledger.invalidate(account);
    assertEquals(GateState.BYPASSED, access.gateState(owner, "owner", false));
    loggedIn = false;
    assertEquals(GateState.UNLINKED, access.gateState(owner, "owner", false));
    assertFalse(access.decide(owner, "owner", GuardedAction.BLOCK_BREAK, false).allowed());
  }

  @Test
  void manualVerificationAndBypassesRequireLoginButJoinGraceDoesNot() {
    streams.manuallyVerify(owner, "owner", "event");
    new BypassService(players, clock).grant(guest, "guest", operator, null, "event");
    loggedIn = false;
    for (UUID id : List.of(owner, guest)) {
      sessions.playerJoined(id);
      assertEquals(GateState.UNLINKED, access.gateState(id, "name", false));
      assertFalse(access.decide(id, "name", GuardedAction.BLOCK_BREAK, false).allowed());
    }
    var grace =
        new AccessService(
            runtime.access(players),
            sessions,
            new StreamGuardPolicy(EnumSet.of(GuardedAction.BLOCK_BREAK), Duration.ofMinutes(2)),
            clock);
    assertEquals(
        AccessDecision.Reason.GRACE_PERIOD,
        grace.decide(owner, "owner", GuardedAction.BLOCK_BREAK, true).reason());
    loggedIn = true;
    assertEquals(GateState.VERIFIED, access.gateState(owner, "owner", false));
    assertEquals(GateState.BYPASSED, access.gateState(guest, "guest", false));
    loggedIn = false;
    runtime.stop();
    wire(open(new Config(false, "", "")));
    assertEquals(GateState.VERIFIED, access.gateState(owner, "owner", false));
    assertEquals(GateState.BYPASSED, access.gateState(guest, "guest", false));
    assertTrue(access.decide(operator, "operator", GuardedAction.BLOCK_BREAK, true).allowed());
  }

  private final List<UUID> kicked = new ArrayList<>();
  private final List<Runnable> kicks = new ArrayList<>();
  private final LinkSessions auth = new LinkSessions();
  private final Map<Class<? extends Event>, EventExecutor> events = new HashMap<>();

  private StreamGuardListener join(Player player, boolean ownership) {
    runtime.stop();
    logins = auth;
    wire(
        open(
            new Config(
                ownership,
                "https://example.test",
                runtime.settings.oauth().enrollmentFile(),
                true)));
    var guard =
        new StreamGuardListener(
            access,
            sessions,
            auth,
            messages,
            runtime.settings,
            (task, ticks) -> {
              assertEquals(140L, ticks);
              kicks.add(task);
            },
            null,
            onboarding::openOnEntry);
    auth.register(
        getClass().getClassLoader(),
        false,
        events::put,
        guard::onLogin,
        runtime::invalidate,
        errors::add);
    AuthMeApi.getInstance().authenticated = player;
    var join = new PlayerJoinEvent(player, (String) null);
    guard.onJoin(join);
    auth.onJoin(join);
    return guard;
  }

  private void fire(Event event) throws Exception {
    events.get(event.getClass()).execute(auth, event);
  }

  private final List<Runnable> delayed = new ArrayList<>();
  private int pickers;
  private boolean online = true;

  private StreamGuardListener entryGuard(AccessService service) {
    return new StreamGuardListener(
        service,
        sessions,
        auth,
        messages,
        runtime.settings,
        (task, ticks) -> {
          assertEquals(20L, ticks);
          delayed.add(task);
        },
        blockedRecipes,
        onboarding::openOnEntry);
  }

  @Test
  void onlyUnlinkedPlayersGetOnePickerAfterEntry() {
    var config = new YamlConfiguration();
    config.set("onboarding.provider-picker.providers.twitch.slot", 11);
    runtime.stop();
    wire(open(new BukkitSettingsReader(config)));
    var guard = entryGuard(access);
    var player = player(guest);
    openWindow = TestInventoryView.personal(player);
    guard.onJoin(new PlayerJoinEvent(player, (String) null));
    guard.onLogin(player, () -> true);
    said("/stream setup");
    assertEquals(0, pickers);
    assertEquals(1, delayed.size());
    delayed.remove(0).run();
    assertEquals(1, pickers);
    assertTrue(chat.isEmpty());

    streams.link(owner, "owner", TWITCH, "channel");
    guard.onJoin(new PlayerJoinEvent(player(owner), (String) null));
    streams.verify(owner, "owner");
    guard.onJoin(new PlayerJoinEvent(player(owner), (String) null));
    guard.onJoin(new PlayerJoinEvent(player(operator), (String) null));
    assertTrue(delayed.isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"offline", "rejoined", "linked", "busy", "unavailable", "disabled"})
  void pickerSkipsChangedSessionsAndUnavailableSetupSilently(String reason) {
    var config = new YamlConfiguration();
    config.set("onboarding.enabled", !reason.equals("disabled"));
    String provider = reason.equals("unavailable") ? "youtube" : "twitch";
    config.set("onboarding.provider-picker.providers." + provider + ".slot", 11);
    runtime.stop();
    wire(open(new BukkitSettingsReader(config)));
    var guard = entryGuard(access);
    var player = player(guest);
    openWindow = TestInventoryView.personal(player);
    guard.onJoin(new PlayerJoinEvent(player, (String) null));
    said("/stream setup");
    switch (reason) {
      case "offline" -> online = false;
      case "rejoined" -> {
        guard.onJoin(new PlayerJoinEvent(player(guest), (String) null));
        said("/stream setup");
      }
      case "linked" -> streams.link(guest, "guest", TWITCH, "channel");
      case "busy" -> openWindow = TestInventoryView.chest(player);
    }
    if (reason.equals("disabled")) assertTrue(delayed.isEmpty());
    else delayed.get(0).run();
    assertEquals(0, pickers);
    assertTrue(chat.isEmpty(), chat.toString());
  }

  @ParameterizedTest
  @CsvSource({"0,120,1800", "12000,120,1200", "34800,120,120", "42000,120,120", "0,0,0"})
  void joinGraceUsesTotalPlaytimeOnce(int ticks, int ordinary, int expected) {
    var config = new YamlConfiguration();
    config.set("enforcement.grace-period-seconds", ordinary);
    runtime.stop();
    wire(open(new BukkitSettingsReader(config)));
    playedTicks = ticks;
    var guard = entryGuard(access);
    guard.onJoin(new PlayerJoinEvent(player(guest), (String) null));
    assertEquals(
        Duration.ofSeconds(expected), access.joinAccess(guest, "guest", false).remainingGrace());
    assertEquals(
        expected > 0, access.decide(guest, "guest", GuardedAction.BLOCK_BREAK, false).allowed());
    assertEquals(1, statisticReads);
  }

  @ParameterizedTest
  @CsvSource({
    "en,30 minutes,1 minute,59 seconds,1 second",
    "es,30 minutos,1 minuto,59 segundos,1 segundo",
    "ca,30 minuts,1 minut,59 segons,1 segon"
  })
  void entryRoundsDownInThePlayersLanguage(
      String language, String minutes, String minute, String seconds, String second) {
    locales.put(guest, Locale.forLanguageTag(language));
    var policy = new StreamGuardPolicy(EnumSet.allOf(GuardedAction.class), Duration.ofMinutes(30));
    var player = player(guest);
    for (var example :
        Map.of(1800000, minutes, 119999, minute, 59999, seconds, 1999, second).entrySet()) {
      var guard = guardAfterJoin(policy, Duration.ofMillis(1800000 - example.getKey()));
      guard.onJoin(new PlayerJoinEvent(player, (String) null));
      guard.onLogin(player, () -> true);
      assertTrue(chat.get(0).matches(".*" + example.getValue() + "\\b.*"), chat.toString());
      chat.clear();
    }
  }

  @Test
  void plainJoinShowsConfiguredGraceOnceAndSkipsVerifiedAndBypassedPlayers() {
    runtime.stop();
    wire(open(new Config(false, "", "")));
    var guard =
        guardAfterJoin(
            new StreamGuardPolicy(EnumSet.allOf(GuardedAction.class), Duration.ofSeconds(37)),
            Duration.ZERO);
    guard.onJoin(new PlayerJoinEvent(player(guest), (String) null));
    guard.onLogin(player(guest), () -> true);
    assertEquals(1, chat.size());
    assertTrue(chat.get(0).contains("Per jugar aquí"), chat.toString());
    assertTrue(chat.get(0).contains("Pots jugar"));
    assertTrue(chat.get(0).contains("37 segons"));
    said("/stream setup");

    streams.link(owner, "owner", TWITCH, "channel");
    guard.onJoin(new PlayerJoinEvent(player(owner), (String) null));
    assertEquals(1, chat.size());
    assertTrue(chat.get(0).contains("37 segons"));
    said("/stream verify");
    streams.verify(owner, "owner");
    guard.onJoin(new PlayerJoinEvent(player(owner), (String) null));
    guard.onJoin(new PlayerJoinEvent(player(operator), (String) null));
    new BypassService(players, clock).grant(guest, "guest", operator, null, "event");
    guard.onJoin(new PlayerJoinEvent(player(guest), (String) null));
    assertTrue(chat.isEmpty(), chat.toString());
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 30, 180})
  void entryNeverPromisesMoreTimeThanGraceOrTheJoinKickAllows(int kickDelay) {
    var config = new YamlConfiguration();
    config.set("enforcement.grace-period-seconds", 120);
    config.set("enforcement.first-time-grace-seconds", 0);
    config.set("enforcement.unlinked.kick-on-join", true);
    config.set("enforcement.unlinked.kick-delay-seconds", kickDelay);
    runtime.stop();
    wire(open(new BukkitSettingsReader(config)));
    var guard =
        new StreamGuardListener(
            access,
            sessions,
            auth,
            messages,
            runtime.settings,
            (task, ticks) -> {
              assertEquals(kickDelay == 0 ? 1L : kickDelay * 20L, ticks);
              kicks.add(task);
            },
            null,
            onboarding::openOnEntry);

    guard.onJoin(new PlayerJoinEvent(player(guest), (String) null));
    assertEquals(1, chat.size());
    String line = chat.get(0);
    assertTrue(line.contains("/stream setup"));
    switch (kickDelay) {
      case 0 -> assertFalse(line.contains("Pots jugar"), line);
      case 30 -> assertTrue(line.contains("30 segons"), line);
      case 180 -> assertTrue(line.contains("2 minuts"), line);
    }
    assertEquals(1, kicks.size());
    kicks.get(0).run();
    assertEquals(List.of(guest), kicked);
    assertEquals(0, pickers);
  }

  private StreamGuardListener loginEntryGuard(boolean onlineMode, boolean ownership) {
    var config = new YamlConfiguration();
    config.set("oauth.enabled", ownership);
    config.set("oauth.origin", "https://example.test");
    config.set("oauth.cookie-name", "__Host-link");
    config.set("oauth.enrollment-file", runtime.settings.oauth().enrollmentFile());
    config.set("enforcement.grace-period-seconds", 120);
    runtime.stop();
    logins = auth;
    config.set("onboarding.provider-picker.providers.twitch.slot", 11);
    var loaded = open(new BukkitSettingsReader(config));
    wire(new AccountRuntime(loaded.settings, loaded.ledger, Map.of(TWITCH, fake), logins));
    var guard = entryGuard(access);
    auth.register(
        onlineMode ? null : getClass().getClassLoader(),
        onlineMode,
        events::put,
        guard::onLogin,
        runtime::invalidate,
        errors::add);
    return guard;
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void pickerWaitsForAuthMeAndCannotCrossLogouts(boolean ownership) throws Exception {
    var guard = loginEntryGuard(false, ownership);
    var player = player(guest);
    openWindow = TestInventoryView.personal(player);
    var join = new PlayerJoinEvent(player, (String) null);
    guard.onJoin(join);
    auth.onJoin(join);
    if (ownership) assertTrue(chat.isEmpty());
    else said("30 minuts");
    assertTrue(delayed.isEmpty());
    AuthMeApi.getInstance().authenticated = player;
    fire(new LoginEvent(player));
    fire(new LogoutEvent(player));
    fire(new LoginEvent(player));
    delayed.remove(0).run();
    assertEquals(0, pickers);
    delayed.remove(0).run();
    assertEquals(1, pickers);
    assertTrue(delayed.isEmpty());
    if (!ownership) assertTrue(chat.isEmpty());
    assertEquals(1, statisticReads);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void onlineJoinShowsGraceAndOnePickerEvenWhenAuthenticationRegistersFirst(boolean ownership)
      throws Exception {
    var guard = loginEntryGuard(true, ownership);
    var handlers = new HandlerList();
    for (Listener listener : List.of(auth, guard)) {
      var method = listener.getClass().getMethod("onJoin", PlayerJoinEvent.class);
      var handler = method.getAnnotation(EventHandler.class);
      handlers.register(
          new RegisteredListener(
              listener,
              (target, joined) -> {
                try {
                  method.invoke(target, joined);
                } catch (ReflectiveOperationException failure) {
                  throw new EventException(failure);
                }
              },
              handler.priority(),
              plugin,
              handler.ignoreCancelled()));
    }
    var event = new PlayerJoinEvent(player(guest), (String) null);
    for (var registration : handlers.getRegisteredListeners()) {
      registration.callEvent(event);
    }
    assertEquals(1, chat.size());
    assertTrue(chat.get(0).contains("30 minuts"), chat.toString());
    said("/stream setup");
    openWindow = TestInventoryView.personal(event.getPlayer());
    assertEquals(1, delayed.size());
    delayed.remove(0).run();
    assertEquals(1, pickers);
  }

  @Test
  void ownershipWaitsForLoginAndOmitsDisabledGrace() throws Exception {
    runtime.ledger.link(owner, account, "channel");
    var player = player(owner);
    join(player, true);
    assertTrue(chat.isEmpty());
    fire(new LoginEvent(player));
    assertEquals(1, chat.size());
    assertFalse(chat.get(0).contains("Pots jugar"));
    said("/stream verify");
  }

  @Test
  void ownershipShowsOnlyRemainingJoinGraceAndRespectsRevocation() {
    var player = player(owner);
    var policy = new StreamGuardPolicy(EnumSet.allOf(GuardedAction.class), Duration.ofSeconds(120));
    var guard = guardAfterJoin(policy, Duration.ofSeconds(45));
    guard.onJoin(new PlayerJoinEvent(player, (String) null));
    guard.onLogin(player, () -> false);
    assertTrue(chat.isEmpty());
    guard.onLogin(player, () -> true);
    assertEquals(1, chat.size());
    assertTrue(chat.get(0).contains("1 minut"));
    said("/stream setup");
    guardAfterJoin(policy, Duration.ofSeconds(130)).onLogin(player, () -> true);
    assertFalse(chat.get(0).contains("Pots jugar"));
    said("/stream setup");

    runtime.ledger.link(owner, account, "channel");
    streams.verify(owner, "owner");
    guard.onLogin(player, () -> true);
    runtime.ledger.invalidate(account);
    guard.onLogin(player, () -> true);
    assertTrue(chat.isEmpty());
    var afterAllowance =
        guardAfterJoin(
            new StreamGuardPolicy(EnumSet.allOf(GuardedAction.class), Duration.ofHours(2)),
            Duration.ofHours(1));
    afterAllowance.onLogin(player, () -> true);
    assertFalse(chat.get(0).contains("Pots jugar"));
    said("/stream setup");
  }

  @Test
  void joinedIdentityOnlyCountsBetweenAuthMeLoginAndLogout() throws Exception {
    runtime.ledger.link(owner, account, "channel");
    streams.verify(owner, "owner");
    var player = player(owner);
    join(player, true);
    assertTrue(kicks.isEmpty());
    var feed =
        new LiveFeedService(
            runtime.access(players),
            link -> Optional.of(new LiveStreamMetadata("channel", null, null, null, null, null)),
            clock,
            Duration.ofMinutes(3));
    var audience = List.of(new LiveFeedPlayer(owner, "owner"));
    var targets = List.of(new StreamVerificationTarget(owner, "owner"));
    var afterGrace =
        new AccessService(
            runtime.access(players),
            sessions,
            new StreamGuardPolicy(EnumSet.of(GuardedAction.BLOCK_BREAK), Duration.ofMinutes(2)),
            Clock.offset(clock, Duration.ofSeconds(150)));
    for (boolean active : List.of(false, true, false)) {
      if (active) {
        fire(new LoginEvent(player));
      }
      int before = checks;
      assertEquals(active, streams.verifyAll(targets).get(owner).live());
      assertEquals(active, streams.verify(owner, "owner").live());
      assertEquals(before + (active ? 2 : 0), checks);
      assertEquals(active ? 1 : 0, feed.snapshot(audience).streamers().size());
      assertEquals(
          active ? GateState.VERIFIED : GateState.UNLINKED,
          afterGrace.gateState(owner, "owner", false));
      assertEquals(
          active ? AccessDecision.Reason.VERIFIED : AccessDecision.Reason.DENIED,
          afterGrace.decide(owner, "owner", GuardedAction.BLOCK_BREAK, false).reason());
      assertEquals(
          active, afterGrace.decide(owner, "owner", GuardedAction.BLOCK_BREAK, true).allowed());
      assertTrue(kicks.isEmpty());
      if (active) {
        fire(new LogoutEvent(player));
      }
    }
  }

  @Test
  void kickWaitsForLoginAndCannotCrossLogouts() throws Exception {
    var player = player(guest);
    var guard = join(player, true);
    assertTrue(kicks.isEmpty());
    var blocked = new PlayerCommandPreprocessEvent(player, "/home", Set.of());
    guard.onCommand(blocked);
    assertTrue(blocked.isCancelled());
    for (String command : List.of("/login example", "/register example")) {
      var safe = new PlayerCommandPreprocessEvent(player, command, Set.of());
      guard.onCommand(safe);
      assertFalse(safe.isCancelled());
    }
    fire(new LoginEvent(player));
    assertEquals(1, kicks.size());
    fire(new LogoutEvent(player));
    kicks.remove(0).run();
    assertTrue(kicked.isEmpty());
    fire(new LoginEvent(player));
    fire(new LogoutEvent(player));
    fire(new LoginEvent(player));
    kicks.remove(0).run();
    assertTrue(kicked.isEmpty());
    kicks.remove(0).run();
    assertEquals(List.of(guest), kicked);
  }

  @Test
  void operatorBypassWaitsForAuthentication() throws Exception {
    var player = player(operator);
    var guard = join(player, true);
    var blocked = new PlayerCommandPreprocessEvent(player, "/home", Set.of());
    guard.onCommand(blocked);
    assertTrue(blocked.isCancelled());
    fire(new LoginEvent(player));
    assertTrue(kicks.isEmpty());
    assertEquals(GateState.BYPASSED, access.gateState(operator, "operator", true));
  }

  @Test
  void nominationModeStillSchedulesAtJoinOnly() throws Exception {
    var player = player(guest);
    join(player, false);
    assertEquals(1, kicks.size());
    fire(new LoginEvent(player));
    assertEquals(1, kicks.size());
    fire(new LogoutEvent(player));
    kicks.remove(0).run();
    assertEquals(List.of(guest), kicked);
  }
}
