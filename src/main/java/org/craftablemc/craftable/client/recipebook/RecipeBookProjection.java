package org.craftablemc.craftable.client.recipebook;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.craftablemc.craftable.config.CraftableClientConfig;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;

/** 只取可浏览的做法。增强按钮使用独立集合，不写回原版解锁与可合成集合。
 * Read eligible routes. Projected buttons never modify vanilla unlocks or craftability sets. */
public final class RecipeBookProjection {
    private static RecipeBookCatalog catalog;

    private RecipeBookProjection() {}
    public static RecipeBookComponent component(Screen screen) {
        if (screen instanceof org.craftablemc.craftable.client.menu.AmbientInventoryScreen ambient) return ambient.getRecipeBookComponent();
        if (screen instanceof InventoryScreen inventory) return inventory.getRecipeBookComponent();
        if (screen instanceof net.minecraft.client.gui.screens.inventory.CraftingScreen crafting) return crafting.getRecipeBookComponent();
        return null;
    }
    public static boolean active() {
        return modeAllowed() && CraftableClientConfig.recipeBookEnhancementsEnabled()
                && component(Minecraft.getInstance().screen) != null;
    }
    public static boolean modeAllowed() {
        var mode = Minecraft.getInstance().gameMode;
        return mode != null && org.craftablemc.craftable.api.CraftableModePolicy.allows(mode.getPlayerMode());
    }
    public static boolean visible(RecipeHolder<?> recipe) {
        var mc = Minecraft.getInstance();
        boolean brewing = recipe.value() instanceof VanillaBrewingRecipe;
        // 这些 ID 在规划目录里有固定含义，不能让同名数据包条目借另一个成品发出制作请求。
        // These IDs denote built-in routes. A data pack must not display another product for the same request.
        if (!brewing && (CraftingRecipes.DRY_SPONGE_WITH_WATER.equals(recipe.id())
                || VanillaBrewingRecipe.byId(recipe.id()) != null)) return false;
        boolean supported = recipe.value() instanceof CraftingRecipe ? recipe.value().canCraftInDimensions(3, 3)
                : CraftingRecipes.processingStation(recipe.value()) != null
                        && (brewing || recipe.id().getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE));
        return supported && !recipe.value().isSpecial() && !recipe.value().isIncomplete()
                && (brewing || !CraftableClientConfig.unlockedOnly() || mc.player.getRecipeBook().contains(recipe));
    }

    static RecipeBookCatalog catalog() {
        var book = Minecraft.getInstance().player.getRecipeBook();
        if (catalog == null || !catalog.current(book)) catalog = new RecipeBookCatalog(book);
        return catalog;
    }

    public static void clearCatalog() {
        catalog = null;
        RecipeFavorites.clear();
    }

    public static List<RecipeHolder<?>> candidates(RecipeCollection collection) {
        if (collection instanceof RecipeBookEntry) return collection.getRecipes();
        return collection.getRecipes().stream().filter(RecipeBookProjection::visible).toList();
    }

    public static List<RecipeCollection> scope(RecipeBookComponent component) {
        return RecipeBookBrowser.of(component).scope();
    }
}
