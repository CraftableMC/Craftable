package org.craftablemc.craftable.client;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.FurnaceRecipe;
import org.craftablemc.craftable.recipe.NativeStationRecipe;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 配方链与选择浮窗共用同一份工序说明。槽位用途来自配方身份，不取决于图样的轮播帧。
 * Graph and chooser share step metadata. Input roles follow recipe identity, independent of icon rotation. */
record RecipeStepInfo(int gridSize, int sourceWidth, List<Ingredient> ingredients,
        boolean shapeless, @Nullable FurnaceRecipe cooking, @Nullable WorkstationCapability station, ItemStack byproduct) {
    // 链上的需求可能只是整批中的一部分。仍须核对配方身份与产物组件，不能凭物品名挑一个工作站。
    // A demand may use only part of a batch. Match the recipe ID and result components, never infer a station by item.
    @Nullable
    static RecipeStepInfo forStep(ResourceLocation id, ItemStack output) {
        return resolve(id, output, 0);
    }

    @Nullable
    static RecipeStepInfo resolve(ResourceLocation id, ItemStack output, int gridSize) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        var holder = VanillaBrewingRecipe.byId(id);
        if (holder == null) holder = level.getRecipeManager().byKey(CraftingRecipes.nativeRecipeId(id)).orElse(null);
        if (holder == null) return null;
        var recipe = holder.value();
        int size = gridSize;
        if (size == 0) size = recipe.getClass() == ShapedRecipe.class || recipe.getClass() == ShapelessRecipe.class
                ? (recipe.canCraftInDimensions(2, 2) ? 2 : 3) : 1;
        var pattern = of(recipe, size);
        if (pattern == null) return null;
        var result = recipe.getResultItem(level.registryAccess());
        if (!ItemStack.isSameItemSameComponents(result, output) || gridSize != 0 && result.getCount() != output.getCount()) return null;
        if (!CraftingRecipes.DRY_SPONGE_WITH_WATER.equals(id)) return pattern;
        if (pattern.station != WorkstationCapability.FURNACE || !output.is(Items.SPONGE)) return null;
        var input = pattern.ingredients.getFirst();
        if (input.getItems().length != 1 || !input.getItems()[0].is(Items.WET_SPONGE)) return null;
        return new RecipeStepInfo(1, 2, List.of(input, Ingredient.of(Items.BUCKET, Items.LAVA_BUCKET)),
                false, pattern.cooking, pattern.station, new ItemStack(Items.WATER_BUCKET));
    }

    @Nullable
    static RecipeStepInfo of(@Nullable Recipe<?> recipe, int gridSize) {
        if (recipe == null || gridSize < 1 || gridSize > 3) return null;
        if (gridSize == 1) {
            var cooking = FurnaceRecipe.of(recipe);
            var station = cooking == null ? NativeStationRecipe.station(recipe) : cooking.station();
            var inputs = cooking == null ? NativeStationRecipe.ingredients(recipe) : recipe.getIngredients();
            if (station == null || inputs == null) return null;
            int expected = switch (station) {
                case FURNACE, BLAST_FURNACE, SMOKER, CAMPFIRE, STONECUTTER -> 1;
                case BREWING_STAND -> 2;
                case SMITHING_TABLE -> 3;
                default -> -1;
            };
            if (inputs.size() != expected || inputs.stream().anyMatch(Ingredient::isEmpty)) return null;
            var remainder = recipe instanceof VanillaBrewingRecipe brewing ? brewing.reagentRemainder() : ItemStack.EMPTY;
            return new RecipeStepInfo(1, expected, List.copyOf(inputs), false, cooking, station, remainder);
        }
        if (recipe.getClass() == ShapedRecipe.class) {
            var shaped = (ShapedRecipe) recipe;
            int width = shaped.getWidth(), height = shaped.getHeight();
            var inputs = shaped.getIngredients();
            if (width < 1 || width > gridSize || height < 1 || height > gridSize || inputs.size() != width * height)
                return null;
            return new RecipeStepInfo(gridSize, width, List.copyOf(inputs), false, null, null, ItemStack.EMPTY);
        }
        if (recipe.getClass() == ShapelessRecipe.class) {
            var inputs = recipe.getIngredients();
            if (!inputs.isEmpty() && inputs.size() <= gridSize * gridSize)
                return new RecipeStepInfo(gridSize, gridSize, List.copyOf(inputs), true, null, null, ItemStack.EMPTY);
        }
        return null;
    }

    boolean collectsWater() { return byproduct.is(Items.WATER_BUCKET); }

    WorkstationCapability workstation() {
        return switch (gridSize) {
            case 2 -> WorkstationCapability.CRAFTING_2X2;
            case 3 -> WorkstationCapability.CRAFTING_3X3;
            default -> station;
        };
    }

    boolean requiresFuel() { return cooking != null && cooking.requiresFuel(); }
}
