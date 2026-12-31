package com.lutzseverino.streamguard.platform.bukkit;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.event.player.PlayerRecipeBookClickEvent;
import org.bukkit.inventory.BlastingRecipe;
import org.bukkit.inventory.CookingRecipe;
import org.bukkit.inventory.CraftingRecipe;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.SmokingRecipe;

/**
 * Stops a recipe book pick. Bukkit cannot cancel one, but servers place nothing for a recipe that
 * is not registered.
 */
public record BlockedRecipes(Recipe crafting, List<Recipe> smelting) {

  /**
   * The event only accepts the server's own smelting classes, so register each and take it back.
   */
  public static BlockedRecipes create(Server server) {
    var item = new ItemStack(Material.STONE);
    List<CookingRecipe<?>> smelting =
        List.of(
            new FurnaceRecipe(key("furnace"), item, Material.STONE, 0, 1),
            new BlastingRecipe(key("blasting"), item, Material.STONE, 0, 1),
            new SmokingRecipe(key("smoking"), item, Material.STONE, 0, 1));
    return new BlockedRecipes(
        new ShapelessRecipe(key("crafting"), item),
        smelting.stream().map(recipe -> unregistered(server, recipe)).toList());
  }

  private static Recipe unregistered(Server server, CookingRecipe<?> recipe) {
    server.addRecipe(recipe);
    Recipe own = server.getRecipe(recipe.getKey());
    server.removeRecipe(recipe.getKey());
    return own;
  }

  void block(PlayerRecipeBookClickEvent event) {
    if (event.getOriginalRecipe() instanceof CraftingRecipe) {
      event.setRecipe(crafting);
      return;
    }
    for (Recipe recipe : smelting) {
      if (recipe.getClass() == event.getOriginalRecipe().getClass()) {
        event.setRecipe(recipe);
      }
    }
  }

  private static NamespacedKey key(String type) {
    return NamespacedKey.fromString("streamguard:blocked_" + type);
  }
}
