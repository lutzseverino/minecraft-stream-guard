package com.lutzseverino.streamguard.platform.bukkit;

import com.lutzseverino.streamguard.domain.StreamProviderId;
import java.lang.reflect.Proxy;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

@SuppressWarnings("deprecation")
public final class TestInventoryView extends InventoryView {
  private final Player player;
  private final Inventory top;
  private final Inventory bottom;

  public static TestInventoryView picker(Player player, int slot) {
    var holder = new BukkitOnboardingFlow.ProviderPickerHolder();
    holder.addProvider(slot, StreamProviderId.TWITCH, "channel");
    return new TestInventoryView(player, holder, InventoryType.CHEST);
  }

  public static TestInventoryView chest(Player player) {
    return new TestInventoryView(player, null, InventoryType.CHEST);
  }

  public static TestInventoryView merchant(Player player) {
    return new TestInventoryView(player, null, InventoryType.MERCHANT);
  }

  public static TestInventoryView personal(Player player) {
    return new TestInventoryView(player, player, InventoryType.CRAFTING);
  }

  private TestInventoryView(Player player, InventoryHolder holder, InventoryType type) {
    this.player = player;
    top = inventory(holder, type);
    bottom = inventory(player, InventoryType.PLAYER);
  }

  private static Inventory inventory(InventoryHolder holder, InventoryType type) {
    return (Inventory)
        Proxy.newProxyInstance(
            Inventory.class.getClassLoader(),
            new Class<?>[] {Inventory.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "getHolder" -> holder;
                  case "getType" -> type;
                  case "getSize" -> type.getDefaultSize();
                  default -> throw new AssertionError(method);
                });
  }

  public InventoryClickEvent click(int slot) {
    return new InventoryClickEvent(
        this, InventoryType.SlotType.CONTAINER, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL);
  }

  public InventoryDragEvent drag() {
    return new InventoryDragEvent(this, null, new ItemStack(Material.STONE), false, Map.of());
  }

  @Override
  public Player getPlayer() {
    return player;
  }

  @Override
  public Inventory getTopInventory() {
    return top;
  }

  @Override
  public Inventory getBottomInventory() {
    return bottom;
  }

  @Override
  public InventoryType getType() {
    return top.getType();
  }

  @Override
  public String getTitle() {
    return "Choose stream provider";
  }

  @Override
  public String getOriginalTitle() {
    return getTitle();
  }

  @Override
  public void setTitle(String title) {
    throw new UnsupportedOperationException();
  }
}
