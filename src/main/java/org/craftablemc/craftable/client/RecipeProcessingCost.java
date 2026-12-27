package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;
import static org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner.fuelSample;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.recipe.FurnaceRecipe;
import org.craftablemc.craftable.recipe.PlanningInput.FuelSample;

/** 图样只解释单步的静态代价。库存、余热和实际燃料分配仍以整条物品链为准。
 * Explain a single recipe. Only the full plan accounts for stock, shared heat and actual fuel allocation. */
record RecipeProcessingCost(RecipeCardPattern pattern) {
    private static String seconds(FurnaceRecipe recipe) {
        return BigDecimal.valueOf(recipe.ticks() * 5L, 2).stripTrailingZeros().toPlainString();
    }

    String duration() { return seconds(pattern.cooking()) + "s"; }

    @Nullable
    Boolean compression() { return ClientBrowsePlanner.timeCompression(); }

    String label() {
        return Boolean.TRUE.equals(compression()) ? text("cost_now").getString() : duration();
    }

    List<Component> timeTooltip() { return timeTooltip(pattern.cooking()); }

    static List<Component> timeTooltip(FurnaceRecipe recipe) {
        Boolean instant = ClientBrowsePlanner.timeCompression();
        return List.of(text(instant == null ? "cost_time_unknown" : instant ? "cost_instant" : "cost_timed", seconds(recipe)));
    }

    /** 图标和提示使用同一帧号。优先穿插常见例子，其余帧遍历本炉型目录。高炉和烟熏炉已在目录折算。
     * Both icon and tooltip use the same frame. Interleave familiar examples with the catalog rotation.
     * The catalog has already adjusted burn times for the blast furnace and smoker. */
    @Nullable
    private FuelSample sample(long frame) {
        var station = pattern.station();
        if (pattern.selectedFuel() != null) return fuelSample(station, pattern.selectedFuel(), frame);
        switch (pattern.fuel(frame)) {
            case NONE: return null;
            case BLAZE_POWDER: return fuelSample(station, Items.BLAZE_POWDER, frame);
            case LAVA_BUCKET: return fuelSample(station, Items.LAVA_BUCKET, frame);
            case HEAT: break;
        }
        long turn = pattern.collectsWater() ? Math.floorDiv(frame, 2) : frame;
        int slot = Math.floorMod(turn, 12);
        if (slot < 3) {
            var example = switch (slot) {
                case 0 -> Items.COAL;
                case 1 -> Items.STICK;
                default -> pattern.collectsWater() ? Items.CHARCOAL : Items.LAVA_BUCKET;
            };
            var sample = fuelSample(station, example, frame);
            if (sample != null) return sample;
        }
        long index = Math.floorDiv(turn, 12) * 9 + Math.max(0, slot - 3);
        var option = fuelSample(station, null, index);
        // 空桶路线不再画另一只熔岩桶。 / Don't show a second bucket on the empty-bucket route.
        if (pattern.collectsWater() && option != null && option.item() == Items.LAVA_BUCKET) {
            option = fuelSample(station, null, index + 1);
            if (option != null && option.item() == Items.LAVA_BUCKET) return null;
        }
        return option;
    }

    ItemStack fuel(long frame) {
        var sample = sample(frame);
        if (sample == null) return pattern.selectedFuel() == null ? ItemStack.EMPTY : new ItemStack(pattern.selectedFuel());
        int count = pattern.fuel(frame) == RecipeCardPattern.Fuel.LAVA_BUCKET ? 1
                : Math.ceilDiv(pattern.cooking().ticks(), sample.ticks());
        return new ItemStack(sample.item(), count);
    }

    List<Component> fuelTooltip(long frame) {
        var kind = pattern.fuel(frame);
        if (kind == RecipeCardPattern.Fuel.NONE) return List.of();
        var sample = sample(frame);
        if (sample == null) return List.of(text("cost_unknown"));
        int demand = pattern.cooking().ticks();
        int batches = sample.ticks() / demand;
        if (kind == RecipeCardPattern.Fuel.BLAZE_POWDER)
            return List.of(text("cost_brew", batches));

        var lines = new ArrayList<Component>();
        int units = Math.ceilDiv(demand, sample.ticks());
        if (pattern.selectedFuel() != null) lines.add(text("fuel_pinned", units));
        else if (batches == 1) lines.add(text("cost_once"));
        else lines.add(batches > 0 ? text("cost_yield", batches) : text("cost_units", units));
        if (kind == RecipeCardPattern.Fuel.LAVA_BUCKET) {
            lines.add(text(pattern.selectedFuel() == null ? "cost_collect_lava" : "fuel_collect_heat"));
            if (units > 1) lines.add(text("cost_extra_heat"));
        } else {
            if (pattern.collectsWater()) lines.add(text("cost_collect_bucket"));
            if (!sample.remainder().isEmpty()) lines.add(text("cost_return", sample.remainder().getHoverName()));
            if (units + pattern.ingredients().size() > 9) lines.add(text("cost_limit"));
        }
        return lines;
    }
}
