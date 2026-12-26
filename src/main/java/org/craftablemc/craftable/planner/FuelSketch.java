package org.craftablemc.craftable.planner;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.PlanningInput;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 先为所有原料留足份额，再按说明图的加工顺序试分剩余库存。失败不构成缺料证明。
 * Reserve ingredients first, then try leftover stock in sketch order. Failure proves no shortage. */
final class FuelSketch {
    private record Demand(String path, CraftingRecipes.Entry recipe, int batches, int lava) {}
    record Containers(List<ItemStack> needed, boolean covered) {}
    private final Map<String, Containers> containers = new LinkedHashMap<>();

    Containers containers(String path) { return containers.get(path); }
    private final PlanningInput catalog;
    private final CraftRequest request;
    private final List<Demand> demands = new ArrayList<>();
    private final EnumMap<WorkstationCapability, Integer> heat = new EnumMap<>(WorkstationCapability.class);
    private int inspections = 16_384;
    private int batches;

    FuelSketch(PlanningInput catalog, CraftRequest request) {
        this.catalog = catalog;
        this.request = request;
    }

    void demand(String path, CraftingRecipes.Entry entry, int count, int lava) {
        if (batches > catalog.maxFurnaceBatches()) return;
        batches += count;
        demands.add(new Demand(path, entry, count, lava));
    }

    Map<String, PlanView.FuelPreview> allocate(List<ItemStack> stock, List<PlanView.Operation> actual) {
        if (demands.isEmpty() || batches > catalog.maxFurnaceBatches()) return Map.of();
        // 已扣物品已从 stock 移除，实际步骤只能贡献尚未用完的热量。
        // Actual inputs have already left stock. Carry forward only heat left by real operations.
        for (var op : actual) {
            var entry = catalog.find(op.recipe());
            if (entry == null || entry.furnace() == null || !entry.furnace().requiresFuel()) continue;
            var furnace = entry.furnace();
            var inputs = op.inputs();
            int delta = -furnace.ticks();
            for (int i = entry.inputSlots(); i < inputs.size(); i++) delta += catalog.fuelTicks(furnace, inputs.get(i));
            if (entry.collectsWater() && inputs.get(1).is(Items.LAVA_BUCKET)) delta += catalog.fuelTicks(furnace, inputs.get(1));
            if (heat.merge(furnace.station(), delta, Integer::sum) < 0) return Map.of();
        }
        var assigned = new LinkedHashMap<String, List<ItemStack>>();
        var unknown = new java.util.HashSet<String>();
        var shortages = new LinkedHashMap<String, ItemStack>();
        for (var demand : demands) {
            var used = assigned.computeIfAbsent(demand.path, ignored -> new ArrayList<>());
            var furnace = demand.recipe.furnace();
            var pin = request.fuel(demand.path, demand.recipe.id());
            var selected = pin == null ? null : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(pin);
            if (demand.recipe.collectsWater() && selected == Items.LAVA_BUCKET) {
                if (!collectWater(demand, stock)) return Map.of();
                continue;
            }
            for (int b = 0; b < demand.batches; b++) {
                int left = heat.getOrDefault(furnace.station(), 0);
                if (b < demand.lava) left += catalog.fuelTicks(furnace, new ItemStack(Items.LAVA_BUCKET));
                int slots = demand.recipe.inputSlots();
                while (left < furnace.ticks() && slots < 9) {
                    ItemStack best = null;
                    int score = Integer.MAX_VALUE;
                    for (var stack : stock) {
                        if (--inspections < 0) return Map.of();
                        if (stack.isEmpty() || selected != null && !stack.is(selected) || CraftingRecipes.protectedStack(stack)) continue;
                        int ticks = catalog.fuelTicks(furnace, stack);
                        if (ticks <= 0) continue;
                        int cost = CraftSearch.fuelRank(ticks, furnace.ticks() - left);
                        if (cost < score) { best = stack; score = cost; }
                    }
                    if (best == null) break;
                    left += catalog.fuelTicks(furnace, best);
                    ResourceLedger.merge(used, best.copyWithCount(1));
                    best.shrink(1);
                    slots++;
                }
                if (left < furnace.ticks() && selected != null) {
                    // 只计算本段还需要的份数。缺少的燃料不能为后面的步骤提供余热。
                    // Price this deficit only. Absent items never supply heat to later steps.
                    var missing = new ItemStack(selected);
                    int ticks = catalog.fuelTicks(furnace, missing);
                    if (ticks <= 0) return Map.of();
                    if (Math.ceilDiv(furnace.ticks() - left, ticks) > 9 - slots || used.size() > 16) return Map.of();
                    int need = Math.ceilDiv((demand.batches - b) * furnace.ticks() - left, ticks);
                    shortages.merge(demand.path, missing.copyWithCount(need), (a, b2) -> {
                        a.grow(b2.getCount());
                        return a;
                    });
                    heat.put(furnace.station(), 0);
                    break;
                }
                if (left < furnace.ticks() || used.size() > 16) unknown.add(demand.path);
                heat.put(furnace.station(), Math.max(0, left - furnace.ticks()));
            }
        }
        var result = new LinkedHashMap<String, PlanView.FuelPreview>();
        assigned.forEach((path, stacks) -> {
            if (!unknown.contains(path)) result.put(path, new PlanView.FuelPreview(stacks,
                    shortages.getOrDefault(path, ItemStack.EMPTY)));
        });
        return result;
    }

    // 每批接水恰好用一只桶。缺桶时仍可解释本步需要的组合，但不能向别的步骤提供假设余热。
    // Each batch consumes one bucket. Explain missing containers without donating hypothetical heat to another step.
    private boolean collectWater(Demand demand, List<ItemStack> stock) {
        var furnace = demand.recipe.furnace();
        int burn = catalog.fuelTicks(furnace, new ItemStack(Items.LAVA_BUCKET));
        if (burn < furnace.ticks()) return false;
        int left = heat.getOrDefault(furnace.station(), 0);
        var previous = containers.get(demand.path);
        var needed = previous == null ? new ArrayList<ItemStack>() : previous.needed();
        boolean covered = previous == null || previous.covered();
        for (int i = 0; i < demand.batches; i++) {
            boolean cold = left < furnace.ticks();
            var item = cold ? Items.LAVA_BUCKET : Items.BUCKET;
            ResourceLedger.merge(needed, new ItemStack(item));
            boolean found = false;
            for (var stack : stock) {
                if (--inspections < 0) return false;
                if (!stack.isEmpty() && stack.is(item) && !CraftingRecipes.protectedStack(stack)) {
                    stack.shrink(1);
                    found = true;
                    break;
                }
            }
            covered &= found;
            left += (cold ? burn : 0) - furnace.ticks();
        }
        heat.put(furnace.station(), covered ? left : 0);
        containers.put(demand.path, new Containers(needed, covered));
        return true;
    }
}
