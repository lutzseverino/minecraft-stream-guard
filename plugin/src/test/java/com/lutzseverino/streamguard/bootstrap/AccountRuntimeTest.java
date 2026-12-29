package com.lutzseverino.streamguard.bootstrap;

import static com.lutzseverino.streamguard.domain.StreamProviderId.TWITCH;
import static com.lutzseverino.streamguard.domain.StreamProviderId.YOUTUBE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lutzseverino.streamguard.application.AccessService;
import com.lutzseverino.streamguard.application.InMemoryRepository;
import com.lutzseverino.streamguard.application.OAuthLinking;
import com.lutzseverino.streamguard.application.OAuthProvider;
import com.lutzseverino.streamguard.application.SessionRegistry;
import com.lutzseverino.streamguard.application.StreamProviderRegistration;
import com.lutzseverino.streamguard.application.StreamProviderRegistry;
import com.lutzseverino.streamguard.application.StreamService;
import com.lutzseverino.streamguard.application.VerificationResult;
import com.lutzseverino.streamguard.config.SettingsReader;
import com.lutzseverino.streamguard.config.StreamGuardSettings.LiveFeed;
import com.lutzseverino.streamguard.domain.AccountId;
import com.lutzseverino.streamguard.domain.GateState;
import com.lutzseverino.streamguard.domain.GuardedAction;
import com.lutzseverino.streamguard.domain.StreamGuardPolicy;
import com.lutzseverino.streamguard.i18n.MessageService;
import com.lutzseverino.streamguard.platform.bukkit.BukkitAccounts;
import com.lutzseverino.streamguard.platform.bukkit.BukkitLiveFeedServer;
import com.lutzseverino.streamguard.platform.bukkit.BukkitOnboardingFlow;
import com.lutzseverino.streamguard.platform.bukkit.BukkitStreamVerificationRunner;
import com.lutzseverino.streamguard.platform.bukkit.StreamCommand;
import com.lutzseverino.streamguard.platform.bukkit.StreamGuardAdminCommand;
import com.lutzseverino.streamguard.platform.bukkit.StreamGuardListener;
import com.lutzseverino.streamguard.platform.bukkit.TestInventoryView;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.api.chat.ClickEvent;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@SuppressWarnings("deprecation")
class AccountRuntimeTest {
  @TempDir Path temp;
  private final Clock clock = Clock.systemUTC();
  private final SessionRegistry sessions = new SessionRegistry(clock);
  private final InMemoryRepository players = new InMemoryRepository(Map.of());
  private final UUID owner = UUID.randomUUID();
  private final UUID guest = UUID.randomUUID();
  private final UUID operator = UUID.randomUUID();
  private final AccountId account = new AccountId(TWITCH, "stable");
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
  private final StreamProviderRegistry registry =
      new StreamProviderRegistry(
          List.of(
              StreamProviderRegistration.of(
                  TWITCH, link -> VerificationResult.live(TWITCH, "live"))));
  private final Player.Spigot bridge =
      new Player.Spigot() {
        @Override
        public void sendMessage(BaseComponent... parts) {
          assertEquals(ClickEvent.Action.OPEN_URL, parts[0].getClickEvent().getAction());
          url = parts[0].getClickEvent().getValue();
          chat.add(BaseComponent.toPlainText(parts));
        }
      };
  private final Server server =
      (Server)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {Server.class},
              (p, m, a) ->
                  switch (m.getName()) {
                    case "getPlayerExact" -> "owner".equals(a[0]) ? player(owner) : null;
                    case "getOfflinePlayerIfCached" -> "guest".equals(a[0]) ? player(guest) : null;
                    case "getOnlinePlayers" -> List.of(player(owner));
                    default -> throw new AssertionError(m);
                  });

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
                  case "isOp" -> false;
                  case "closeInventory" -> null;
                  case "getName" -> "owner";
                  case "isOnline", "hasPlayedBefore" -> true;
                  case "getServer" -> server;
                  case "spigot" -> bridge;
                  case "locale" -> Locale.forLanguageTag("ca-ES");
                  case "hasPermission" ->
                      (id == null || operator.equals(id)) && "streamguard.admin".equals(a[0]);
                  case "sendMessage" -> {
                    chat.add((String) a[0]);
                    yield null;
                  }
                  default -> throw new AssertionError(m);
                });
  }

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
  private final OAuthLinking.Sessions logins =
      id -> loggedIn ? Optional.of("session") : Optional.empty();
  private AccountRuntime runtime;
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
  private MessageService messages;
  private Path directory;

  private record Config(boolean enabled, String origin, String file) implements SettingsReader {
    public String string(String path, String fallback) {
      return switch (path) {
        case "oauth.origin" -> origin;
        case "oauth.cookie-name" -> "__Host-link";
        case "oauth.enrollment-file" -> file;
        default -> fallback;
      };
    }

    public boolean bool(String path, boolean fallback) {
      return "oauth.enabled".equals(path) ? enabled : fallback;
    }

    public int integer(String path, int fallback) {
      return fallback;
    }

    public List<String> stringList(String path) {
      return List.of();
    }

    public Set<String> keys(String path) {
      return Set.of();
    }
  }

  private AccountRuntime open(Config config) {
    return AccountRuntime.open(config, directory, sessions, clock, logger);
  }

  @BeforeEach
  void setup() throws Exception {
    directory = Files.createDirectory(temp.resolve("plugin"));
    String file = Files.writeString(temp.resolve("enrollment"), "{}").toString();
    messages = new MessageService(directory.toFile(), "en_US", "en_US");
    var loaded = open(new Config(true, "https://example.test", file));
    wire(new AccountRuntime(loaded.settings, loaded.ledger, Map.of(TWITCH, fake, YOUTUBE, fake)));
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
                settings.verification().maximumStatusAge()),
            clock);
    streams = new StreamService(effective, registry, registry, clock);
    Plugin plugin =
        (Plugin)
            Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {Plugin.class}, (p, m, a) -> logger);
    http =
        new BukkitLiveFeedServer(
            plugin, null, new LiveFeed(false, "127.0.0.1", 0, "/api/live", 10, 60, List.of()));
    var accounts =
        runtime.start(
            http,
            clock,
            logins,
            BukkitAccounts.notifications(
                messages,
                main::add,
                this::player,
                p -> streams.verify(p.getUniqueId(), p.getName())),
            messages,
            registry);
    onboarding =
        new BukkitOnboardingFlow(
            null, streams, registry, null, messages, settings.onboarding(), accounts);
    command =
        new StreamCommand(
            streams,
            registry,
            onboarding,
            new BukkitStreamVerificationRunner(null, streams, messages),
            messages,
            accounts);
    admin = new StreamGuardAdminCommand(null, streams, messages, settings, null, accounts);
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
    var start =
        browser.send(
            request(url.substring("https://example.test".length())).build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(302, start.statusCode());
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
    var listener = new StreamGuardListener(afterGrace, sessions, messages, runtime.settings, null);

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

  @Test
  void setupStartsTheSameFlowAndNewLinkSupersedesIt() throws Exception {
    onboarding.choose(player(owner), TWITCH, "channel");
    said("Obre aquest enllaç");
    var previous = callback();
    runPlayer(owner, "link", "twitch");
    assertTrue(
        browser.send(previous, HttpResponse.BodyHandlers.ofString()).body().contains("expired"));
    assertTrue(runtime.ledger.eligible(owner).isEmpty());
    assertTrue(finish().contains("Fet!"));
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
    assertTrue(finish().contains("Fet! El teu compte de Twitch &lt;red&gt;Title&lt;/red&gt;"));
    assertEquals(account, runtime.ledger.eligible(owner).get(0).id());
    assertEquals(GateState.NOT_LIVE, access.gateState(owner, "owner", false));
    assertTrue(chat.isEmpty());
    main.remove(0).run();
    said("<red>Title</red>");
    assertEquals(GateState.VERIFIED, access.gateState(owner, "owner", false));
    runPlayer(owner, "status");
    said("El teu compte verificat");
    runPlayer(guest, "link", "twitch");
    assertTrue(finish().contains("altre jugador"));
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
    said("permission");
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
    assertTrue(finish().contains("No hem pogut desar"));
    var result = new OAuthLinking.Result("en_US", OAuthLinking.Outcome.LINKED, TWITCH, "channel");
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
}
