package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.api.CraftingResultCode.CREATED;
import static org.craftablemc.craftable.api.CraftingResultCode.MISSING_FUEL;
import static org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS;
import static org.craftablemc.craftable.api.CraftingResultCode.PARTIAL_CREATED;
import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;
import static org.craftablemc.craftable.client.GraphStationScenario.count;
import static org.craftablemc.craftable.client.GraphStationScenario.id;
import static org.craftablemc.craftable.client.GraphStationScenario.plan;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;
import static org.craftablemc.craftable.workstation.WorkstationCapability.BLAST_FURNACE;
import static org.craftablemc.craftable.workstation.WorkstationCapability.CAMPFIRE;
import static org.craftablemc.craftable.workstation.WorkstationCapability.FURNACE;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.PlanningInput;
import org.lwjgl.glfw.GLFW;

/** 用真实配方对照整单清单、图中批量和每条支线，折叠或补料不能改变它们的归属。
 * Check graph batches and branch counts against actual plans, including folding and restocking. */
final class GraphFlowScenario {
    static void verify(PlanningInput input) throws Exception {
        verifyBatches(input);
        verifyStone(input);
        verifyFuel(input);
        verifyInputRoles(input);
        verifyCrafter(input);
        System.out.println("GRAPH_FLOW PASS helmet/fence/sticks, template, sword/crafter heat, campfire, brewing and dual roles");
    }

    private static void verifyBatches(PlanningInput input) throws Exception {
        var graph = new PlanGraphWidget(0, 0, 320, 180, ignored -> {});
        var helmet = plan(input, CraftRequest.one(id("diamond_helmet")), CREATED, new ItemStack(Items.DIAMOND_BLOCK));
        show(graph, helmet, "helmet");
        var gems = item(graph, Items.DIAMOND);
        var block = item(graph, Items.DIAMOND_BLOCK);
        require(gems.icon().getCount() == 9 && block.icon().getCount() == 1 && gems.usedFrom(block) == 1
                        && count(helmet.consumed(), Items.DIAMOND_BLOCK) == 1
                        && count(helmet.surplus(), Items.DIAMOND) == 4,
                "Helmet confused nine produced diamonds, five used and four returned");
        label(graph, gems, item(graph, Items.DIAMOND_HELMET), 5);

        var sticks = plan(input, CraftRequest.one(id("stick")), CREATED, new ItemStack(Items.OAK_LOG));
        show(graph, sticks, "sticks");
        var boards = item(graph, Items.OAK_PLANKS);
        var stick = item(graph, Items.STICK);
        require(boards.icon().getCount() == 4 && stick.icon().getCount() == 4 && count(sticks.surplus(), Items.OAK_PLANKS) == 2,
                "A single plank batch lost its surplus or changed the stick output");
        label(graph, boards, stick, 2);

        // 两批木板既做木棍又直接做栅栏。隐藏木棍的上游不应改变另一条支线上的用量。
        // Both sticks and the fence draw on the planks. Folding the stick route cannot reassign its share.
        var fence = plan(input, CraftRequest.one(id("oak_fence")), CREATED, new ItemStack(Items.OAK_LOG, 2));
        show(graph, fence, "fence");
        boards = item(graph, Items.OAK_PLANKS);
        stick = item(graph, Items.STICK);
        var result = item(graph, Items.OAK_FENCE);
        require(boards.icon().getCount() == 8 && count(fence.consumed(), Items.OAK_LOG) == 2
                        && count(fence.surplus(), Items.OAK_PLANKS) == 2 && count(fence.surplus(), Items.STICK) == 2,
                "Fence counted one shared batch twice or returned planks used by another branch");
        label(graph, boards, stick, 2);
        label(graph, boards, result, 4);
        label(graph, stick, result, 2);
        require(graph.foldAt(graph.x(stick) + 8, graph.y(stick) + 8) && item(graph, Items.OAK_PLANKS).icon().getCount() == 8,
                "Folding the sticks hid or resized the shared plank batch");
        label(graph, boards, result, 4);
        graph.keyPressed(32, 0, 0);
        label(graph, boards, stick, 2);
    }

    // 复用同一张图。只缺圆石与两样都缺时，缺口清单一样，燃料分支却必须不同。
    // Reuse the graph. Identical cobblestone deficits must not conceal a change in available fuel.
    private static void verifyStone(PlanningInput input) throws Exception {
        var graph = new PlanGraphWidget(0, 0, 320, 180, ignored -> {});
        var recipe = input.producing(Ingredient.of(Items.STONE)).stream()
                .filter(e -> e.station() == FURNACE && e.requirements().getFirst().ingredient().test(new ItemStack(Items.COBBLESTONE)))
                .findFirst().orElseThrow();
        var request = CraftRequest.one(recipe.id());
        var coal = new ItemStack(Items.COAL);
        var cobble = new ItemStack(Items.COBBLESTONE);
        var empty = plan(input, request, MISSING_INGREDIENTS);
        show(graph, empty, "a03-empty");
        checkStone(graph, empty, false, false);
        var stocked = plan(input, request, MISSING_INGREDIENTS, coal);
        show(graph, stocked, "a03-coal");
        checkStone(graph, stocked, false, true);
        var full = plan(input, request, CREATED, coal, cobble);
        show(graph, full, "a03-both");
        checkStone(graph, full, true, true);
        var unfueled = plan(input, request, MISSING_FUEL, cobble);
        show(graph, unfueled, "a03-cobblestone");
        checkStone(graph, unfueled, true, false);
        graph.show(stocked);
        checkStone(graph, stocked, false, true);
        graph.show(empty);
        checkStone(graph, empty, false, false);
        var mixed = plan(input, request, MISSING_INGREDIENTS, new ItemStack(Items.STICK), new ItemStack(Items.BAMBOO, 2));
        graph.show(mixed);
        require(item(graph, Items.STICK).icon().getCount() == 1 && item(graph, Items.BAMBOO).icon().getCount() == 2
                && mixed.consumed().isEmpty(), "Mixed preview lost a fuel or charged an unmade stone");
        var pending = PlanView.from(input, request, org.craftablemc.craftable.planner.SearchResult.blocked(
                org.craftablemc.craftable.api.CraftingResultCode.SEARCH_BUDGET_EXCEEDED), java.util.List.of(), java.util.List.of(coal));
        graph.show(pending);
        placeholder(graph, root(graph), 1);
    }

    static void checkStone(PlanGraphWidget graph, PlanView view, boolean cobble, boolean coal) {
        var stone = root(graph);
        var input = item(graph, Items.COBBLESTONE);
        require(stone.station == FURNACE && stone.icon().is(Items.STONE) && stone.children.contains(input.id)
                        && input.icon().getCount() == 1 && input.explanation == !cobble,
                "Stone lost the cobblestone input or its supplied frame, cobblestone=" + cobble + " coal=" + coal);
        if (coal) {
            var fuel = item(graph, Items.COAL);
            require(!fuel.explanation && fuel.icon().getCount() == 1 && stone.children.contains(fuel.id)
                            && graph.items().stream().noneMatch(Cell::fuelPlaceholder),
                    "Available coal was grey, detached or accompanied by a stale flame");
        } else {
            var demand = placeholder(graph, stone, 1);
            require(demand.explanation && demand.icon().isEmpty() && graph.items().stream().noneMatch(c -> c.icon().is(Items.COAL)),
                    "Removing coal retained its icon or an available fuel frame");
        }
        if (!cobble) require(view.missing().size() == 1 && view.missing().getFirst().count() == 1
                        && view.missing().getFirst().alternatives().stream().anyMatch(s -> s.is(Items.COBBLESTONE)),
                "Expected one cobblestone deficit, got " + view.missing());
        if (cobble && coal) {
            require(view.missing().isEmpty() && view.consumed().size() == 2 && count(view.consumed(), Items.COBBLESTONE) == 1
                            && count(view.consumed(), Items.COAL) == 1 && count(view.primary(), Items.STONE) == 1
                            && stone.fuelFrom(item(graph, Items.COAL)) == 1 && view.surplus().isEmpty(),
                    "Complete stone plan must charge exactly one coal and one cobblestone");
        } else require(view.operations().isEmpty() && view.consumed().isEmpty() && view.primary().isEmpty()
                        && view.surplus().isEmpty() && view.drops().isEmpty(),
                "Stone explanation leaked into actual processing or settlement");
    }

    private static void verifyFuel(PlanningInput input) throws Exception {
        var selected = new ArrayList<String>();
        var graph = new PlanGraphWidget(0, 0, 320, 180, selected::addAll);
        var sword = blastRoutes(input, "iron_sword");
        var fuelTargets = new ArrayList<CraftRequest.InputKey>();
        graph.fuelSelector((paths, recipe) -> paths.forEach(path -> fuelTargets.add(CraftRequest.InputKey.fuel(path, recipe))));
        var iron = new ItemStack(Items.RAW_IRON, 2);
        var stick = new ItemStack(Items.STICK);
        var missing = plan(input, sword, MISSING_FUEL, iron, stick);
        show(graph, missing, "sword-missing");
        var flame = placeholder(graph, item(graph, Items.IRON_INGOT), 2);
        // 合并的铁锭格须把火苗指回实际烧炼路径，不能转去选铁剑或燃料本身的配方。
        // A grouped ingot's flame must edit the smelting paths, not the sword or the fuel's production route.
        var expected = missing.nodes().stream().filter(n -> (n.reference().isEmpty() || n.toProduce() > 0)
                        && sword.selections().containsKey(n.path()))
                .map(n -> CraftRequest.InputKey.fuel(n.path(), sword.selections().get(n.path()))).toList();
        graph.onClick(graph.x(flame) + 8, graph.y(flame) + 8, 0);
        require(!expected.isEmpty() && fuelTargets.size() == expected.size() && fuelTargets.containsAll(expected),
                "The shared flame targeted " + fuelTargets + " instead of " + expected);
        fuelTargets.clear();
        require(graph.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0) && graph.keyPressed(GLFW.GLFW_KEY_F, 0, 0)
                        && fuelTargets.size() == 2 * expected.size()
                        && expected.stream().allMatch(key -> java.util.Collections.frequency(fuelTargets, key) == 2),
                "Flame keyboard actions changed their bound recipe or paths");
        fuelTargets.clear();
        var hint = graph.tooltip(flame);
        require(flame.icon().isEmpty() && selected.isEmpty() && hint.contains(text("heat_supply", 2))
                        && hint.contains(text("coal_example", 1L))
                        && missing.consumed().isEmpty() && missing.surplus().isEmpty(),
                "Fuel hint charged stock, opened a production route or lost the two-item illustration: " + hint);
        GraphPresentationScenario.capture(graph, "flow-fuel-hint", flame.id);
        var supplied = plan(input, sword, CREATED, iron, stick, new ItemStack(Items.COAL));
        show(graph, supplied, "sword-coal");
        var coal = item(graph, Items.COAL);
        var ingot = item(graph, Items.IRON_INGOT);
        require(ingot.icon().getCount() == 2 && ingot.usedFrom(coal) == 1 && ingot.fuelFrom(coal) == 1
                        && count(supplied.consumed(), Items.COAL) == 1, "Refueling did not replace the flame with one coal");

        var beef = new ItemStack(Items.BEEF);
        show(graph, plan(input, CraftRequest.one(id("cooked_beef_from_smoking")), MISSING_FUEL, beef), "smoker-missing");
        placeholder(graph, item(graph, Items.COOKED_BEEF), 1);
        show(graph, plan(input, CraftRequest.one(id("cooked_beef_from_campfire_cooking")), CREATED, beef), "campfire");
        var steak = item(graph, Items.COOKED_BEEF);
        require(steak.station == CAMPFIRE && steak.children.size() == 1 && steak.fuelFrom(item(graph, Items.BEEF)) == 0,
                "Cooking on a campfire inherited a fuel charge");

        var brew = CraftRequest.one(ProcessingStationScenario.AWKWARD);
        var water = PotionContents.createItemStack(Items.POTION, Potions.WATER);
        var wart = new ItemStack(Items.NETHER_WART);
        show(graph, plan(input, brew, MISSING_FUEL, water, wart), "brew-missing");
        var powder = placeholder(graph, root(graph), 1);
        graph.onClick(graph.x(powder) + 8, graph.y(powder) + 8, 0);
        require(powder.icon().is(Items.BLAZE_POWDER) && fuelTargets.isEmpty() && selected.isEmpty(),
                "Brewing showed a generic flame or offered a replacement for fixed blaze powder");
        var brewed = plan(input, brew, CREATED, water, wart, new ItemStack(Items.BLAZE_POWDER));
        show(graph, brewed, "brew-paid");
        require(root(graph).fuelFrom(item(graph, Items.BLAZE_POWDER)) == 1 && count(brewed.consumed(), Items.BLAZE_POWDER) == 1
                        && ItemStack.matches(root(graph).icon(), PotionContents.createItemStack(Items.POTION, Potions.AWKWARD)),
                "The brewing hint did not become a real fuel input on the intended potion");
    }

    private static void verifyInputRoles(PlanningInput input) throws Exception {
        var graph = new PlanGraphWidget(0, 0, 400, 240, ignored -> {});
        // 同一种原木各用一根做原料和燃料。只看物品身份会把两种用途合成一个格子。
        // One log is the ingredient, the other heats it. Equal stacks do not make the roles interchangeable.
        var charcoal = input.producing(Ingredient.of(Items.CHARCOAL)).stream()
                .filter(e -> e.station() == FURNACE)
                .findFirst().orElseThrow();
        show(graph, plan(input, CraftRequest.one(charcoal.id()), CREATED, new ItemStack(Items.OAK_LOG, 2)), "charcoal");
        var logs = graph.items().stream().filter(c -> c.icon().is(Items.OAK_LOG)).toList();
        require(logs.size() == 2 && logs.stream().allMatch(c -> root(graph).usedFrom(c) == 1)
                        && logs.stream().mapToInt(root(graph)::fuelFrom).sum() == 1
                        && logs.stream().filter(c -> graph.tooltip(c).contains(text("as_fuel"))).count() == 1,
                "Smelting a log with a log lost the distinction between fuel and material");

        var collect = CraftRequest.one(CraftingRecipes.DRY_SPONGE_WITH_WATER);
        var wet = new ItemStack(Items.WET_SPONGE);
        var bucket = new ItemStack(Items.BUCKET);
        // 缺海绵时也按实际添火次序解释两批。熔岩桶既供热又接第一桶水，余火只需另一个空桶。
        // Even without sponges, one lava bucket heats both runs and collects the first output. Only one empty bucket follows.
        var lava = new CraftRequest(collect.recipe(), 2, false, false, collect.policy(), Map.of(),
                Map.of(CraftRequest.InputKey.fuel("0", collect.recipe()), id("lava_bucket")));
        var water = plan(input, lava, MISSING_INGREDIENTS, new ItemStack(Items.LAVA_BUCKET), bucket);
        graph.show(water);
        require(item(graph, Items.LAVA_BUCKET).icon().getCount() == 1 && item(graph, Items.BUCKET).icon().getCount() == 1
                && graph.items().stream().noneMatch(Cell::fuelPlaceholder) && water.consumed().isEmpty(),
                "Water collection charged the second run for another heat source");
        // 选择木炭后煤炭只能作为燃料，不能代替木炭短路这条说明链。
        // Once charcoal is selected, existing coal can fuel it but cannot silently satisfy the torch's OR input.
        var torch = input.find(id("torch"));
        var path = "0." + torch.requirements().stream().filter(r -> r.ingredient().test(new ItemStack(Items.CHARCOAL)))
                .findFirst().orElseThrow().slot();
        var preferred = new CraftRequest(torch.id(), 1, false, false, collect.policy(), Map.of(path, charcoal.id()),
                Map.of(CraftRequest.InputKey.fuel(path, charcoal.id()), id("coal")));
        var torchView = plan(input, preferred, MISSING_INGREDIENTS, new ItemStack(Items.COAL));
        graph.show(torchView);
        require(item(graph, Items.CHARCOAL).station == FURNACE && !item(graph, Items.COAL).explanation
                && torchView.consumed().isEmpty(), "Existing coal erased the chosen charcoal step");
        show(graph, plan(input, collect, MISSING_FUEL, wet, bucket), "sponge-missing");
        placeholder(graph, root(graph), 1);
        show(graph, plan(input, collect, CREATED, wet, bucket, new ItemStack(Items.COAL)), "sponge-coal");
        var empty = item(graph, Items.BUCKET);
        require(root(graph).fuelFrom(empty) == 0 && root(graph).usedFrom(empty) == 1
                        && root(graph).fuelFrom(item(graph, Items.COAL)) == 1 && item(graph, Items.WATER_BUCKET).byproduct,
                "An empty collection bucket paid for heat or lost its water");

        // 复制出的两个模板只用一个。种子、整批产量和最终余量是三笔不同的数。
        // One of the two copied templates is spent. Keep seed, gross output and final leftover distinct.
        var template = Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE;
        var upgrade = plan(input, CraftRequest.one(id("netherite_sword_smithing")), CREATED, new ItemStack(template),
                new ItemStack(Items.DIAMOND, 7), new ItemStack(Items.NETHERRACK), new ItemStack(Items.DIAMOND_SWORD),
                new ItemStack(Items.NETHERITE_INGOT));
        show(graph, upgrade, "template");
        var copy = graph.items().stream().filter(c -> count(c.made, template) == 2).findFirst().orElseThrow();
        var seed = graph.items().stream().filter(c -> c.icon().is(template) && c.made.isEmpty()).findFirst().orElseThrow();
        require(copy.usedFrom(seed) == 1 && copy.icon().getCount() == 2 && count(upgrade.surplus(), template) == 1,
                "Template copy merged into its own seed or lost the second template");
        label(graph, copy, root(graph), 1);
    }

    // 单缺燃料不会授权部分合成。先缺两种矿石，只准备工作台，再补齐炉料，验证两条路线共用余热。
    // Fuel failure alone cannot authorize partial preparation. Withhold both ores first, then check heat reuse after restocking.
    private static void verifyCrafter(PlanningInput input) throws Exception {
        var graph = new PlanGraphWidget(0, 0, 400, 240, ignored -> {});
        var crafter = blastRoutes(input, "crafter");
        var iron = new ItemStack(Items.RAW_IRON, 5);
        var ore = new ItemStack(Items.REDSTONE_ORE, 2);
        var dropper = new ItemStack(Items.DROPPER);
        var planks = new ItemStack(Items.WARPED_PLANKS, 4);
        var partial = plan(input, crafter.withPartial(true), PARTIAL_CREATED, dropper, planks);
        show(graph, partial, "crafter-partial");
        var first = placeholder(graph, item(graph, Items.IRON_INGOT), 5);
        var second = placeholder(graph, item(graph, Items.REDSTONE), 2);
        require(first != second && item(graph, Items.IRON_INGOT).estimated.getCount() == 5
                        && item(graph, Items.IRON_INGOT).made.isEmpty() && count(partial.surplus(), Items.IRON_INGOT) == 0
                        && partial.consumed().size() == 1 && count(partial.consumed(), Items.WARPED_PLANKS) == 4
                        && partial.operations().size() == 1 && partial.operations().getFirst().output().is(Items.CRAFTING_TABLE),
                "The partial crafter conflated fuel hints or charged for more than the table");
        var full = plan(input, crafter, CREATED, iron, ore, dropper, planks, new ItemStack(Items.COAL));
        show(graph, full, "crafter-coal");
        var coal = item(graph, Items.COAL);
        require(item(graph, Items.IRON_INGOT).fuelFrom(coal) + item(graph, Items.REDSTONE).fuelFrom(coal) == 1
                        && count(full.consumed(), Items.COAL) == 1, "Seven blasting operations charged for a second fuel");
    }

    private static CraftRequest blastRoutes(PlanningInput input, String target) {
        var pins = new TreeMap<String, ResourceLocation>();
        for (var slot : input.find(id(target)).requirements()) {
            if (slot.ingredient().test(new ItemStack(Items.IRON_INGOT)))
                pins.put("0." + slot.slot(), id("iron_ingot_from_blasting_raw_iron"));
            if (slot.ingredient().test(new ItemStack(Items.REDSTONE)))
                pins.put("0." + slot.slot(), input.producing(Ingredient.of(Items.REDSTONE)).stream()
                        .filter(e -> e.station() == BLAST_FURNACE && e.requirements().getFirst().ingredient().test(new ItemStack(Items.REDSTONE_ORE)))
                        .findFirst().orElseThrow().id());
        }
        return new CraftRequest(id(target), 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
    }

    private static void show(PlanGraphWidget graph, PlanView view, String name) throws Exception {
        graph.show(view);
        GraphRoutingScenario.verifyGeometry(graph, name);
        if (view.code() == CREATED) require(graph.items().stream().noneMatch(Cell::fuelPlaceholder), name + " kept a stale fuel hint");
        GraphPresentationScenario.capture(graph, "flow-" + name);
    }

    private static Cell root(PlanGraphWidget graph) {
        return graph.items().stream().filter(Cell::root).findFirst().orElseThrow();
    }

    private static Cell item(PlanGraphWidget graph, Item item) {
        var cells = graph.items().stream().filter(c -> c.icon().is(item)).toList();
        require(cells.size() == 1, "Expected a single " + item + " cell, got " + cells.stream().map(c -> c.id).toList());
        return cells.getFirst();
    }

    private static Cell placeholder(PlanGraphWidget graph, Cell step, int units) {
        var hints = graph.items().stream().filter(c -> c.fuelPlaceholder() && step.children.contains(c.id)).toList();
        require(hints.size() == 1 && hints.getFirst().fuelUnits == units && hints.getFirst().paths.isEmpty()
                        && hints.getFirst().operations.isEmpty() && step.usedFrom(hints.getFirst()) == 0,
                "Expected a single uncharged fuel hint for " + units + " operations at " + step.id);
        return hints.getFirst();
    }

    private static void label(PlanGraphWidget graph, Cell source, Cell target, int count) {
        String end = target.hasStation() ? target.stepId() : target.id;
        require(target.usedFrom(source) == count
                        && graph.labels().stream().filter(l -> l.link().source().equals(source.id)
                                && l.link().target().equals(end) && l.count() == count).count() == 1,
                "Expected " + count + " on " + source.id + " -> " + end + ", got " + graph.labels());
    }
}
