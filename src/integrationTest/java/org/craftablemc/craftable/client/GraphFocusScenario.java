package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.api.CraftingResultCode.CREATED;
import static org.craftablemc.craftable.api.CraftingResultCode.MISSING_INGREDIENTS;
import static org.craftablemc.craftable.client.CraftingPlanOverlay.text;
import static org.craftablemc.craftable.client.GraphStationScenario.count;
import static org.craftablemc.craftable.client.GraphStationScenario.id;
import static org.craftablemc.craftable.client.GraphStationScenario.plan;
import static org.craftablemc.craftable.client.PlanningClientFixture.field;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.planner.SearchResult;
import org.craftablemc.craftable.recipe.PlanningInput;

/** 分开验证分配、可用位置和实际绘制。共用带清单的离屏详情，不替换在线审阅。
 * Test allocations, available positions and rendered amounts separately in the isolated review with its live summary. */
final class GraphFocusScenario {
    static void verify(Minecraft mc, PlanningInput input, Field projection) throws Exception {
        var screen = GraphSummaryScenario.review(mc, id("oak_fence"));
        var fence = plan(input, CraftRequest.one(id("oak_fence")), CREATED, new ItemStack(Items.OAK_LOG, 2));
        var graph = show(mc, screen, projection, fence);
        var boards = item(graph, Items.OAK_PLANKS);
        var sticks = item(graph, Items.STICK);
        var target = item(graph, Items.OAK_FENCE);
        var routes = graph.connections();
        var marks = graph.labels();
        require(target.usedFrom(boards) == 4 && sticks.usedFrom(boards) == 2 && target.usedFrom(sticks) == 2
                && marks.size() >= 3 && graph.visibleLabels().isEmpty(), "Missing allocation or leaked idle label");
        var outputs = Map.of(edge(boards.id, sticks.id), 2, edge(boards.id, target.stepId()), 4);
        var inputs = Map.of(edge(boards.id, target.stepId()), 4, edge(sticks.id, target.stepId()), 2);
        capture(mc, screen, graph, "idle", "", Map.of());
        var hint = capture(mc, screen, graph, "boards", boards.id, outputs);
        require(hint.contains(text("branch_use", sticks.icon().getHoverName(), 2).getString())
                        && hint.contains(text("branch_use", target.icon().getHoverName(), 4).getString())
                        && hint.contains(text("extra_count", 2).getString()),
                "Plank tooltip lost a consumer or counted its share twice: " + hint);
        capture(mc, screen, graph, "table", target.stepId(), inputs);
        capture(mc, screen, graph, "fence", target.id, inputs);
        graph.editing(boards.paths.getFirst());
        capture(mc, screen, graph, "override", target.id, inputs);
        capture(mc, screen, graph, "editing", "", outputs);
        graph.editing("");
        capture(mc, screen, graph, "clear", "", Map.of());

        var last = mc.getLastInputType();
        try {
            mc.setLastInputType(InputType.KEYBOARD_ARROW);
            graph.setFocused(true);
            // 右键折叠会把焦点留在物品，再展开后仍可用上下键切到紧邻的工作站。
            // Fold and reopen to focus the output, then move to its workstation with the keyboard.
            require(graph.foldAt(graph.x(target) + 8, graph.y(target) + 8) && graph.keyPressed(32, 0, 0),
                    "Could not restore folded target");
            var geometry = graph.routingNodes();
            graph.keyPressed(264, 0, 0);
            capture(mc, screen, graph, "keyboard", "", inputs);
            var stickUse = Map.of(edge(sticks.id, target.stepId()), 2);
            capture(mc, screen, graph, "pointer", sticks.id, stickUse);
            graph.keyPressed(265, 0, 0);
            graph.keyPressed(264, 0, 0);
            capture(mc, screen, graph, "stationary-pointer", sticks.id, inputs);
            capture(mc, screen, graph, "resume", boards.id, outputs);
            require(geometry == graph.routingNodes(), "Keyboard focus rerouted the graph");
        } finally {
            graph.setFocused(false);
            mc.setLastInputType(last);
        }
        require(routes.equals(graph.connections()) && marks.equals(graph.labels()), "Reopening changed branch geometry");
        graph.foldAt(graph.x(sticks) + 8, graph.y(sticks) + 8);
        var folded = capture(mc, screen, graph, "folded", boards.id, Map.of(edge(boards.id, target.stepId()), 4));
        require(folded.contains(text("branch_use", sticks.icon().getHoverName(), 2).getString())
                && folded.contains(text("extra_count", 2).getString()), "Hidden branch was allocated to leftovers");

        var mixed = plan(input, CraftRequest.one(id("crimson_fence")), CREATED,
                new ItemStack(Items.CRIMSON_PLANKS, 4), new ItemStack(Items.OAK_LOG));
        screen = GraphSummaryScenario.review(mc, id("crimson_fence"));
        graph = show(mc, screen, projection, mixed);
        boards = item(graph, Items.OAK_PLANKS);
        sticks = item(graph, Items.STICK);
        capture(mc, screen, graph, "crimson", boards.id, Map.of(edge(boards.id, sticks.id), 2));
        verifyGold(mc, input, GraphSummaryScenario.review(mc, id("golden_chestplate")), projection);
        GraphViewportScenario.verify(mc, fence, projection);
        System.out.println("GRAPH_FOCUS PASS idle, boards, station, root, keyboard, edit, fold, crimson, gold estimate/stock/live");
    }

    private static void verifyGold(Minecraft mc, PlanningInput input, CraftingPlanOverlay screen, Field projection)
            throws Exception {
        var recipe = input.producing(Ingredient.of(Items.GOLD_INGOT)).stream()
                .filter(e -> e.requirements().getFirst().ingredient().test(new ItemStack(Items.GOLD_BLOCK)))
                .findFirst().orElseThrow();
        var pins = new TreeMap<String, ResourceLocation>();
        var target = id("golden_chestplate");
        input.find(target).requirements().forEach(r -> pins.put("0." + r.slot(), recipe.id()));
        var request = new CraftRequest(target, 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
        var blocked = SearchResult.blocked(MISSING_INGREDIENTS);
        var missing = PlanView.from(input, request, blocked, List.of(), List.of());
        var graph = show(mc, screen, projection, missing);
        var gold = item(graph, Items.GOLD_INGOT);
        var chest = item(graph, Items.GOLDEN_CHESTPLATE);
        int x = graph.x(gold), y = graph.y(gold);
        require(gold.estimated.getCount() == 9 && gold.icon().getCount() == 9 && gold.made.isEmpty()
                && gold.paths.size() == 8 && chest.usedFrom(gold) == 8 && missing.surplus().isEmpty()
                && !GraphSummaryScenario.line(screen).contains(text("surplus_summary", "").getString()),
                "Missing gold conflated eight demands, nine forecast outputs and real surplus");
        var inputLabels = Map.of(edge(gold.id, chest.stepId()), 8);
        String hint = capture(mc, screen, graph, "gold-missing", gold.id, inputLabels);
        require(hint.contains(text("possible_batch", 1, Items.GOLD_BLOCK.getDescription(), 9, Items.GOLD_INGOT.getDescription()).getString())
                        && hint.contains(text("branch_need", chest.icon().getHoverName(), 8).getString())
                        && !hint.contains(text("extra_count", 1).getString()), "An estimate promised leftover gold: " + hint);
        capture(mc, screen, graph, "gold-table", chest.stepId(), inputLabels);
        var full = plan(input, request, CREATED, new ItemStack(Items.GOLD_BLOCK));
        graph = show(mc, screen, projection, full);
        gold = item(graph, Items.GOLD_INGOT);
        require(gold.estimated.isEmpty() && gold.icon().getCount() == 9 && count(full.surplus(), Items.GOLD_INGOT) == 1
                && graph.x(gold) == x && graph.y(gold) == y, "Supplying the block moved the batch or lost the real surplus");
        capture(mc, screen, graph, "gold-ready", gold.id, inputLabels);

        // 同一槽用一锭现货，另十五锭由两块补足。不能把现货也乘进预计产量。
        // A loose ingot and two projected blocks supply sixteen slots. Do not scale stock with the forecast.
        var two = new CraftRequest(target, 2, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
        graph.show(PlanView.from(input, two, blocked, List.of(), List.of(new ItemStack(Items.GOLD_INGOT))));
        chest = item(graph, Items.GOLDEN_CHESTPLATE);
        var ingots = graph.items().stream().filter(c -> c.icon().is(Items.GOLD_INGOT)).toList();
        var batch = ingots.stream().filter(c -> !c.estimated.isEmpty()).findFirst().orElseThrow();
        var loose = ingots.stream().filter(c -> c.estimated.isEmpty()).findFirst().orElseThrow();
        require(ingots.size() == 2 && batch.icon().getCount() == 18 && chest.usedFrom(batch) == 15
                && loose.icon().getCount() == 1 && chest.usedFrom(loose) == 1, "Stock was counted as projected output");
        require(graph.stepTooltip(chest).contains(text("need", 16, Items.GOLD_INGOT.getDescription())),
                "The table did not sum stock and top-up demand");
        var nuggets = input.producing(Ingredient.of(Items.GOLD_INGOT)).stream()
                .filter(e -> e.requirements().getFirst().ingredient().test(new ItemStack(Items.GOLD_NUGGET)))
                .findFirst().orElseThrow();
        var changed = new TreeMap<>(pins);
        changed.replaceAll((path, old) -> nuggets.id());
        var other = new CraftRequest(target, 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, changed);
        graph.show(missing);
        // 换成金粒合成会多出工作台。当前编辑的金锭应该留在放大后的位置。
        // Repacking nuggets adds a table. The edited ingot must keep its magnified screen position.
        gold = item(graph, Items.GOLD_INGOT);
        graph.editing(gold.paths.getFirst());
        graph.zoomAt(graph.x(gold) + 12, graph.y(gold) + 12, 1);
        int anchorX = graph.x(gold), anchorY = graph.y(gold);
        graph.show(PlanView.from(input, other, blocked, List.of(), List.of()));
        var repacked = item(graph, Items.GOLD_INGOT);
        require(graph.scale() == 1.25 && Math.abs(graph.x(repacked) - anchorX) <= 1
                        && Math.abs(graph.y(repacked) - anchorY) <= 1,
                "Changing the pinned recipe reset zoom or displaced the edited ingot");
        require(repacked.estimated.getCount() == 8 && repacked.recipes.equals(List.of(nuggets.id()))
                        && repacked.hasStation() && graph.items().stream().noneMatch(c -> c.icon().is(Items.GOLD_BLOCK)),
                "Changing the pinned recipe kept the old forecast, station or block");
        graph.show(missing);
        require(item(graph, Items.GOLD_INGOT).icon().getCount() == 9, "Previous forecast survived a recipe change");
    }

    private static PlanGraphWidget show(Minecraft mc, CraftingPlanOverlay screen, Field projection, PlanView view)
            throws Exception {
        projection.set(screen, view);
        screen.init(mc, mc.screen.width, mc.screen.height);
        return (PlanGraphWidget) field(screen, "graph");
    }

    private static Cell item(PlanGraphWidget graph, Item item) {
        return graph.items().stream().filter(c -> c.icon().is(item)).findFirst().orElseThrow();
    }

    private static String edge(String from, String to) { return from + " -> " + to; }

    private static String capture(Minecraft mc, CraftingPlanOverlay screen, PlanGraphWidget graph, String name,
            String hover, Map<String, Integer> expected) throws Exception {
        var routes = graph.connections();
        var marks = graph.labels();
        int x = hover.isEmpty() ? -1 : graph.x(hover) + 8;
        int y = hover.isEmpty() ? -1 : graph.y(hover) + 8;
        var hint = GraphSummaryScenario.capture(mc, screen, "graph-focus-" + name, x, y);
        var actual = new TreeMap<String, Integer>();
        for (var label : graph.visibleLabels()) actual.put(edge(label.link().source(), label.link().target()), label.count());
        require(actual.equals(expected) && actual.size() == graph.visibleLabels().size(), name + " saw " + actual + ", expected " + expected);
        require(routes == graph.connections() && marks == graph.labels(), name + " replaced geometry on hover");
        return hint;
    }
}
