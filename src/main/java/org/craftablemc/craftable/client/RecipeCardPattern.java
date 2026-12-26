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
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.FurnaceRecipe;
import org.craftablemc.craftable.recipe.NativeStationRecipe;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 只投影已知原版布局，配方数据不授予执行权限。
 * Project only known vanilla layouts. Recipe data does not grant authority to execute. */
record RecipeCardPattern(int gridSize, int sourceWidth, List<Ingredient> ingredients,
        boolean shapeless, @Nullable FurnaceRecipe cooking, @Nullable WorkstationCapability station, ItemStack byproduct) {
    enum Fuel { NONE, HEAT, LAVA_BUCKET, BLAZE_POWDER }

    /** 配方由当前同步目录提供。接水和酿造使用各自的虚拟身份，不能按成品猜做法。
     * Resolve the synchronized recipe by ID. Water collection and brewing have distinct virtual identities. */
    @Nullable
    static RecipeCardPattern forCandidate(PlanView.Candidate candidate) {
        return resolve(candidate.recipe(), candidate.output(), candidate.gridSize());
    }

    // 链上的需求可能只是整批中的一部分。仍须核对配方身份与产物组件，不能凭物品名挑一个工作站。
    // A demand may use only part of a batch. Match the recipe ID and result components, never infer a station by item.
    @Nullable
    static RecipeCardPattern forStep(ResourceLocation id, ItemStack output) {
        return resolve(id, output, 0);
    }

    @Nullable
    private static RecipeCardPattern resolve(ResourceLocation id, ItemStack output, int gridSize) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        var holder = level.getRecipeManager().byKey(CraftingRecipes.nativeRecipeId(id))
                .orElseGet(() -> VanillaBrewingRecipe.byId(id));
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
        return new RecipeCardPattern(1, 2, List.of(input, Ingredient.of(Items.BUCKET, Items.LAVA_BUCKET)),
                false, pattern.cooking, pattern.station, new ItemStack(Items.WATER_BUCKET));
    }

    @Nullable
    static RecipeCardPattern of(@Nullable Recipe<?> recipe, int gridSize) {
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
            return new RecipeCardPattern(1, expected, List.copyOf(inputs), false, cooking, station, remainder);
        }
        if (recipe.getClass() == ShapedRecipe.class) {
            var shaped = (ShapedRecipe) recipe;
            int width = shaped.getWidth(), height = shaped.getHeight();
            var inputs = shaped.getIngredients();
            if (width < 1 || width > gridSize || height < 1 || height > gridSize || inputs.size() != width * height)
                return null;
            return new RecipeCardPattern(gridSize, width, List.copyOf(inputs), false, null, null, ItemStack.EMPTY);
        }
        if (recipe.getClass() == ShapelessRecipe.class) {
            var inputs = recipe.getIngredients();
            if (!inputs.isEmpty() && inputs.size() <= gridSize * gridSize)
                return new RecipeCardPattern(gridSize, gridSize, List.copyOf(inputs), true, null, null, ItemStack.EMPTY);
        }
        return null;
    }

    Ingredient ingredient(int column, int row) {
        int index = row * sourceWidth + column;
        return column < sourceWidth && index < ingredients.size() ? ingredients.get(index) : Ingredient.EMPTY;
    }

    ItemStack input(int column, int row, long frame) {
        var options = ingredient(column, row).getItems();
        return options.length == 0 ? ItemStack.EMPTY : options[Math.floorMod(frame, options.length)];
    }

    boolean collectsWater() { return byproduct.is(Items.WATER_BUCKET); }

    WorkstationCapability workstation() {
        return switch (gridSize) {
            case 2 -> WorkstationCapability.CRAFTING_2X2;
            case 3 -> WorkstationCapability.CRAFTING_3X3;
            default -> station;
        };
    }

    @Nullable
    RecipeProcessingCost cost() { return cooking == null ? null : new RecipeProcessingCost(this); }

    /** 火焰表示供热需求，实际燃料由整链分配。接水用的熔岩桶可同时供热，只画一次。
     * A flame denotes heat demand. The chain allocates fuel. Show the dual-purpose lava bucket only once. */
    Fuel fuel(long frame) {
        if (cooking == null || !cooking.requiresFuel()) return Fuel.NONE;
        if (station == WorkstationCapability.BREWING_STAND) return Fuel.BLAZE_POWDER;
        if (collectsWater() && input(1, 0, frame).is(Items.LAVA_BUCKET)) return Fuel.LAVA_BUCKET;
        return Fuel.HEAT;
    }
}
