package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.PlanningClientFixture.require;
import static org.craftablemc.craftable.workstation.WorkstationCapability.BLAST_FURNACE;
import static org.craftablemc.craftable.workstation.WorkstationCapability.CRAFTING_2X2;
import static org.craftablemc.craftable.workstation.WorkstationCapability.CRAFTING_3X3;
import static org.craftablemc.craftable.workstation.WorkstationCapability.FURNACE;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.PlanGraphProjection.Cell;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.config.DirectPreparationPolicy;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.CraftSearch;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.planner.ResourceLedger;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.planner.SearchResult;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.PlanningInput;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 在同一份真实配方目录上改变测试材料和做法，图标必须跟着步骤走。不会改写在线预览、背包或授权。
 * Vary stock and routes against the same recipe catalog. Icons must follow the steps without touching live previews, stock or grants. */
final class GraphStationScenario {
    static void verify() throws Exception {
        var catalog = (PlanningInput.Catalog) RecipeChoiceChecks.read(ClientBrowsePlanner.class, null, "CATALOG");
        var input = catalog.bind(true, false, Set.of(), DirectPreparationPolicy.DEFAULT, WorkstationCapability.PROCESSING_MASK, 64);
        var shortChain = scene(input, "planks", CraftRequest.one(id("oak_planks")), new ItemStack(Items.OAK_LOG));
        require(shortChain.size() == 2 && shortChain.stream().noneMatch(Cell::hasStation)
                        && shortChain.stream().anyMatch(c -> c.station == CRAFTING_2X2), "2x2 chain acquired an icon or elbow");
        var pick = scene(input, "pickaxe", CraftRequest.one(id("diamond_pickaxe")),
                new ItemStack(Items.DIAMOND, 3), new ItemStack(Items.OAK_LOG));
        require(pick.stream().filter(Cell::hasStation).count() == 1 && made(pick, CRAFTING_3X3, Items.DIAMOND_PICKAXE) == 1
                        && made(pick, CRAFTING_2X2, Items.STICK) == 4, "Pickaxe chain lost its table or shared stick batch");
        verifyLeggings(input, 7);
        verifyLeggings(input, 0);
        verifyLeggings(input, 3);
        verifyDrying(input, CraftingRecipes.DRY_SPONGE, Items.BUCKET);
        verifyDrying(input, CraftingRecipes.DRY_SPONGE_WITH_WATER, Items.WATER_BUCKET);
        verifyPartialRepeater(input);
        verifyUnusedPreparation(input);
        verifyMixedSketch(input);

        // 两次拆锭走同一路径。第一锭来自库存，第二锭才需要加工。
        // Two nugget batches use the same demand path. Only the second ingot needs processing.
        var nuggets = scene(input, "stock-and-smelt", CraftRequest.one(id("iron_nugget")).withBatches(2),
                new ItemStack(Items.IRON_INGOT), new ItemStack(Items.IRON_ORE), new ItemStack(Items.COAL));
        var iron = nuggets.stream().filter(c -> count(c.needs, Items.IRON_INGOT) > 0).toList();
        var product = nuggets.stream().filter(Cell::root).findFirst().orElseThrow();
        require(iron.size() == 2 && iron.stream().allMatch(c -> count(c.needs, Items.IRON_INGOT) == 1)
                        && iron.stream().allMatch(c -> product.usedFrom(c) == 1)
                        && iron.stream().filter(c -> c.operations.isEmpty() && !c.hasStation() && c.made.isEmpty()).count() == 1
                        && iron.stream().filter(Cell::hasStation).count() == 1
                        && iron.getFirst().paths.equals(iron.getLast().paths), "Stock and smelted ingots lost their distinct sources");
        GraphFlowScenario.verify(input);
        System.out.println("GRAPH_STATIONS PASS planks/pickaxe/leggings/stock-and-smelt/sponge partial/references/mixed-sketch station clicks and operation ownership");
    }

    // 缺石头时，两支火把可以先做。中继器直接需要的那一份红石仍来自火把下方已经拆开的同一块。
    // Without stone both torches can still be prepared. The repeater's own dust comes from the block unpacked under the first torch.
    private static void verifyPartialRepeater(PlanningInput input) throws Exception {
        var cells = scene(input, "partial-repeater", CraftRequest.one(id("repeater")).withPartial(true),
                new ItemStack(Items.REDSTONE_BLOCK), new ItemStack(Items.STICK, 2));
        var dust = cells.stream().filter(c -> count(c.needs, Items.REDSTONE) > 0).toList();
        require(dust.size() == 1 && count(dust.getFirst().made, Items.REDSTONE) == 9
                        && count(dust.getFirst().needs, Items.REDSTONE) == 3 && dust.getFirst().operations.size() == 1
                        && dust.getFirst().paths.size() == 3 && dust.getFirst().parents.contains("0")
                        && cells.stream().anyMatch(c -> c.children.contains(dust.getFirst().id) && count(c.made, Items.REDSTONE_TORCH) > 0)
                        && made(cells, CRAFTING_2X2, Items.REDSTONE_TORCH) == 2,
                "The missing repeater detached its direct dust demand from the torches' actual batch");
    }

    // 第一把镐使用现成木棍，第二把缺钻石。新做的木棍和成本仍需展示，但不能算到第一把上。
    // The first pick used stock sticks. Those made for the blocked second pick must stay visible with their own costs.
    private static void verifyUnusedPreparation(PlanningInput input) throws Exception {
        var cells = scene(input, "partial-pickaxes", CraftRequest.one(id("diamond_pickaxe")).withBatches(2).withPartial(true),
                new ItemStack(Items.DIAMOND, 3), new ItemStack(Items.STICK, 2), new ItemStack(Items.OAK_LOG));
        var pick = cells.stream().filter(Cell::root).findFirst().orElseThrow();
        var sticks = cells.stream().filter(c -> count(c.made, Items.STICK) > 0).findFirst().orElseThrow();
        require(count(pick.made, Items.DIAMOND_PICKAXE) == 1 && count(pick.inputs, Items.STICK) == 2
                        && !pick.children.contains(sticks.id) && count(sticks.made, Items.STICK) == 4
                        && count(sticks.inputs, Items.OAK_PLANKS) == 2
                        && cells.stream().mapToInt(c -> count(c.needs, Items.OAK_LOG)).sum() == 1,
                "Unused sticks disappeared or were charged to the completed pickaxe");
    }

    // 自动槽可用橡木现货，缺口由白桦原木补齐。另一槽指定白桦，只能共享补做的部分。
    // The automatic slot may use stock oak. Only the planks from the birch log can supply the pinned sibling.
    private static void verifyMixedSketch(PlanningInput input) throws Exception {
        var stick = input.find(id("stick"));
        var birch = id("birch_planks");
        var pins = new TreeMap<String, ResourceLocation>();
        for (var slot : stick.requirements()) pins.put("0." + slot.slot(), birch);
        var request = new CraftRequest(stick.id(), 2, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE,
                Map.of("0." + stick.requirements().getLast().slot(), birch));
        var view = PlanView.from(input, request, SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS),
                List.of(), List.of(new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.BIRCH_LOG)));
        var cells = scene("mixed-sketch", view);
        var boards = cells.stream().filter(c -> c.recipes.contains(birch)).toList();
        require(boards.size() == 1 && boards.getFirst().station == CRAFTING_2X2 && boards.getFirst().icon().is(Items.BIRCH_PLANKS)
                        && count(boards.getFirst().needs, Items.BIRCH_PLANKS) == 3 && !boards.getFirst().children.isEmpty()
                        && Set.copyOf(boards.getFirst().paths).equals(pins.keySet())
                        && cells.stream().anyMatch(c -> count(c.needs, Items.OAK_PLANKS) == 1 && c.children.isEmpty() && c.recipes.isEmpty())
                        && cells.stream().allMatch(c -> c.operations.isEmpty() && c.made.isEmpty()),
                "Stock oak obscured the shared birch route or a hypothetical craft acquired actual outputs");

        var fixed = new CraftRequest(stick.id(), 2, false, false, request.policy(), pins);
        var onlyBirch = scene("pinned-sketch", PlanView.from(input, fixed,
                SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS), List.of(), List.of(new ItemStack(Items.OAK_PLANKS))));
        require(onlyBirch.stream().noneMatch(c -> c.icon().is(Items.OAK_PLANKS))
                        && onlyBirch.stream().filter(c -> c.recipes.contains(birch))
                                .mapToInt(c -> count(c.needs, Items.BIRCH_PLANKS)).sum() == 4,
                "Stock oak replaced an explicitly selected birch input");
    }

    // 铁锭图标完全相同。分别固定两种炉型，再混用它们，验证每种炉型只扣一次煤且保留自己的选择路径。
    // Identical ingot icons conceal different methods. Each active furnace type must keep its own pins and one coal charge.
    private static void verifyLeggings(PlanningInput input, int smelt) throws Exception {
        var target = input.find(id("iron_leggings"));
        var recipes = input.producing(Ingredient.of(Items.IRON_INGOT)).stream()
                .filter(e -> e.station() == FURNACE || e.station() == BLAST_FURNACE)
                .filter(e -> e.requirements().getFirst().ingredient().test(new ItemStack(Items.IRON_ORE)))
                .collect(java.util.stream.Collectors.toMap(CraftingRecipes.Entry::station, CraftingRecipes.Entry::id));
        var pins = new TreeMap<String, ResourceLocation>();
        for (var slot : target.requirements())
            pins.put("0." + slot.slot(), recipes.get(pins.size() < smelt ? FURNACE : BLAST_FURNACE));
        int coal = smelt == 0 || smelt == 7 ? 1 : 2;
        var request = new CraftRequest(target.id(), 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
        // 一份煤只能供给一个炉型，同一炉型下的多条缺矿路径则共享余热。
        // One coal covers sibling ore deficits on one station type, never two different types.
        var sketch = PlanView.from(input, request, SearchResult.blocked(CraftingResultCode.MISSING_INGREDIENTS),
                List.of(), List.of(new ItemStack(Items.COAL)));
        var projected = PlanGraphProjection.project(sketch, Map.of()).values();
        require(projected.stream().mapToInt(c -> count(c.needs, Items.COAL)).sum() == 1
                        && projected.stream().filter(Cell::fuelPlaceholder).count() == coal - 1
                        && sketch.consumed().isEmpty(), "One coal incorrectly shared across " + smelt + " smelts");
        var cells = scene(input, "leggings-" + smelt + "-smelt", request, new ItemStack(Items.IRON_ORE, 7), new ItemStack(Items.COAL, coal));
        require(made(cells, FURNACE, Items.IRON_INGOT) == smelt && made(cells, BLAST_FURNACE, Items.IRON_INGOT) == 7 - smelt
                        && made(cells, CRAFTING_3X3, Items.IRON_LEGGINGS) == 1
                        && cells.stream().mapToInt(c -> count(c.needs, Items.COAL)).sum() == coal
                        && cells.stream().mapToInt(c -> count(c.needs, Items.IRON_ORE)).sum() == 7,
                "Leggings routes mixed stations, costs or outputs for " + smelt + " smelts");
        var iron = cells.stream().filter(c -> count(c.made, Items.IRON_INGOT) > 0).toList();
        require(iron.size() == coal && cells.stream().noneMatch(Cell::fuelPlaceholder)
                        && iron.stream().allMatch(c -> c.operations.size() == count(c.made, Items.IRON_INGOT)
                                && count(c.inputs, Items.COAL) == 1 && cells.stream().mapToInt(c::fuelFrom).sum() == 1),
                "Reused heat split an ingot batch or charged fuel twice for " + smelt + " smelts");
        var paths = new TreeMap<String, ResourceLocation>();
        for (var cell : iron)
            for (var path : cell.paths) require(paths.put(path, recipes.get(cell.station)) == null, "Duplicate iron path " + path);
        require(paths.equals(pins), "Grouped iron routes crossed or dropped pins: " + paths + " expected " + pins);
    }

    private static void verifyDrying(PlanningInput input, ResourceLocation recipe, Item bucket) throws Exception {
        var cells = scene(input, recipe.getPath(), CraftRequest.one(recipe), new ItemStack(Items.WET_SPONGE), new ItemStack(Items.LAVA_BUCKET));
        var sponge = cells.stream().filter(c -> c.id.equals("0")).findFirst().orElseThrow();
        var lava = cells.stream().filter(c -> c.icon().is(Items.LAVA_BUCKET)).findFirst().orElseThrow();
        require(sponge.station == FURNACE && sponge.secondary.size() == 1 && cells.stream().filter(Cell::hasStation).count() == 1
                        && sponge.usedFrom(lava) == 1 && sponge.fuelFrom(lava) == 1 && cells.stream().noneMatch(Cell::fuelPlaceholder)
                        && cells.stream().anyMatch(c -> c.id.equals(sponge.secondary.getFirst()) && c.primary.equals(sponge.id)
                                && c.byproduct == (bucket == Items.WATER_BUCKET) && c.operations.isEmpty() && count(c.made, bucket) == 1)
                        && cells.stream().mapToInt(c -> count(c.needs, Items.LAVA_BUCKET)).sum() == 1,
                "Drying duplicated the dual-purpose fuel or detached its bucket: " + recipe);
    }

    private static List<Cell> scene(PlanningInput input, String name, CraftRequest request, ItemStack... stock) throws Exception {
        var expected = request.partial() ? CraftingResultCode.PARTIAL_CREATED : CraftingResultCode.CREATED;
        return scene(name, plan(input, request, expected, stock));
    }

    static PlanView plan(PlanningInput input, CraftRequest request, CraftingResultCode expected, ItemStack... stock) {
        var sources = new ArrayList<ResourceLedger.Source>();
        for (int i = 0; i < stock.length; i++) sources.add(new ResourceLedger.Source("graph-stations", i, stock[i]));
        var result = new CraftSearch(input, request, sources, new SearchBudget(1_000_000_000L),
                SearchBudget.DEFAULT_MAX_STEPS, ignored -> null).run();
        require(result.code() == expected, request.recipe() + " expected " + expected + " but got " + result);
        return PlanView.from(input, request, result, List.of(), List.of(stock));
    }

    private static List<Cell> scene(String name, PlanView view) throws Exception {
        var identity = view.reviewIdentity();
        var selected = new ArrayList<String>();
        var graph = new PlanGraphWidget(0, 0, 480, 320, selected::addAll);
        graph.show(view);
        GraphRoutingScenario.verifyGeometry(graph, name);
        if (graph.items().size() == 2 && graph.items().stream().noneMatch(Cell::hasStation))
            require(graph.y(graph.items().getFirst()) == graph.y(graph.items().getLast()), name + " unnecessary elbow");
        var operations = new HashSet<Integer>();
        for (var cell : graph.items()) {
            for (int op : cell.operations) {
                var step = view.operations().get(op);
                require(operations.add(op) && cell.paths.contains(step.path()), name + " duplicate or misplaced step " + op);
            }
            if (!cell.hasStation()) continue;
            int x = graph.x(cell.stepId()), y = graph.y(cell.stepId());
            require(x + 16 < graph.x(cell) && !graph.stepTooltip(cell).isEmpty(), name + " misplaced or silent station " + cell.id);
            if (cell.station == FURNACE && cell.operations.size() == 7) {
                var lines = graph.stepTooltip(cell).stream().map(net.minecraft.network.chat.Component::getString).toList();
                require(lines.contains(CraftingPlanOverlay.text("step_count", 7).getString())
                                && lines.contains(CraftingPlanOverlay.text("item_count", 1, new ItemStack(Items.COAL).getHoverName()).getString())
                                && lines.contains(CraftingPlanOverlay.text("item_count", 7, new ItemStack(Items.IRON_ORE).getHoverName()).getString()),
                        "The furnace tooltip must charge seven ores but only one coal");
                GraphPresentationScenario.capture(graph, "station-furnace-focus", cell.stepId());
            }
            selected.clear();
            graph.onClick(x + 8, y + 8, 0);
            require(!selected.isEmpty() && selected.equals(cell.paths), name + " station click lost paths for " + cell.id);
            selected.clear();
            graph.onClick(graph.x(cell) + 13, graph.y(cell) + 13, 0);
            require(selected.equals(cell.paths), name + " product selected a different route from its station");
        }
        require(operations.size() == view.operations().size() && identity.equals(view.reviewIdentity()),
                name + " dropped operations or modified the reviewed plan");
        GraphPresentationScenario.capture(graph, "station-" + name);
        return graph.items();
    }

    private static int made(List<Cell> cells, WorkstationCapability station, Item item) {
        return cells.stream().filter(c -> c.station == station).mapToInt(c -> count(c.made, item)).sum();
    }

    static int count(List<ItemStack> stacks, Item item) {
        return stacks.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum();
    }

    static ResourceLocation id(String name) { return ResourceLocation.withDefaultNamespace(name); }
}
