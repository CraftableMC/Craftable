package org.craftablemc.craftable.client;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.recipe.FurnaceRecipe;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 只投影已知原版布局，配方数据不授予执行权限。
 * Project only known vanilla layouts. Recipe data does not grant authority to execute. */
record RecipeCardPattern(RecipeStepInfo step, @Nullable Item selectedFuel) {
    enum Fuel { NONE, HEAT, LAVA_BUCKET, BLAZE_POWDER }

    /** 配方由当前同步目录提供。接水和酿造使用各自的虚拟身份，不能按成品猜做法。
     * Resolve the synchronized recipe by ID. Water collection and brewing have distinct virtual identities. */
    @Nullable
    static RecipeCardPattern forCandidate(PlanView.Candidate candidate) {
        return from(RecipeStepInfo.resolve(candidate.recipe(), candidate.output(), candidate.gridSize()));
    }

    @Nullable
    static RecipeCardPattern of(@Nullable Recipe<?> recipe, int gridSize) {
        return from(RecipeStepInfo.of(recipe, gridSize));
    }

    @Nullable
    private static RecipeCardPattern from(@Nullable RecipeStepInfo step) {
        return step == null ? null : new RecipeCardPattern(step, null);
    }

    int gridSize() { return step.gridSize(); }
    int sourceWidth() { return step.sourceWidth(); }
    List<Ingredient> ingredients() { return step.ingredients(); }
    boolean shapeless() { return step.shapeless(); }
    @Nullable FurnaceRecipe cooking() { return step.cooking(); }
    @Nullable WorkstationCapability station() { return step.station(); }
    ItemStack byproduct() { return step.byproduct(); }
    boolean collectsWater() { return step.collectsWater(); }
    WorkstationCapability workstation() { return step.workstation(); }
    boolean selectableFuel() { return step.requiresFuel() && station() != WorkstationCapability.BREWING_STAND; }

    Ingredient ingredient(int column, int row) {
        int index = row * sourceWidth() + column;
        return column < sourceWidth() && index < ingredients().size() ? ingredients().get(index) : Ingredient.EMPTY;
    }

    ItemStack input(int column, int row, long frame) {
        if (collectsWater() && column == 1 && row == 0 && selectedFuel != null)
            return new ItemStack(selectedFuel == Items.LAVA_BUCKET ? Items.LAVA_BUCKET : Items.BUCKET);
        var options = ingredient(column, row).getItems();
        return options.length == 0 ? ItemStack.EMPTY : options[Math.floorMod(frame, options.length)];
    }

    @Nullable
    RecipeProcessingCost cost() { return cooking() == null ? null : new RecipeProcessingCost(this); }

    /** 火焰表示供热需求，实际燃料由整链分配。接水用的熔岩桶可同时供热，只画一次。
     * A flame denotes heat demand. The chain allocates fuel. Show the dual-purpose lava bucket only once. */
    Fuel fuel(long frame) {
        if (!step.requiresFuel()) return Fuel.NONE;
        if (station() == WorkstationCapability.BREWING_STAND) return Fuel.BLAZE_POWDER;
        if (collectsWater() && input(1, 0, frame).is(Items.LAVA_BUCKET)) return Fuel.LAVA_BUCKET;
        return Fuel.HEAT;
    }
}
