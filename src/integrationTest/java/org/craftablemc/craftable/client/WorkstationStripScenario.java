package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.api.CraftingResultCode.CREATED;
import static org.craftablemc.craftable.client.GraphStationScenario.id;
import static org.craftablemc.craftable.client.GraphStationScenario.plan;
import static org.craftablemc.craftable.client.PlanningClientFixture.field;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;
import static org.craftablemc.craftable.workstation.WorkstationCapability.BLAST_FURNACE;
import static org.craftablemc.craftable.workstation.WorkstationCapability.CRAFTING_3X3;
import static org.craftablemc.craftable.workstation.WorkstationCapability.FURNACE;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.IntStream;
import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.config.DirectPreparationPolicy;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.recipe.PlanningInput;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 只重复已知图标，验证窄画布的分界，不增加注册项或改变授权快照。
 * Repeat existing icons to exercise narrow canvases without new capabilities or changes to the grant. */
final class WorkstationStripScenario {
    private static List<WorkstationIcon> icons(int count) {
        var kinds = WorkstationIcon.ICONS;
        return IntStream.range(0, count).mapToObj(i -> kinds.get(i % kinds.size())).toList();
    }

    static void verify(Minecraft mc, CraftingPlanOverlay screen) throws Exception {
        var strip = screen.stationBar();
        var icons = icons(37);
        // 末项的右边缘恰好落在画布边缘。缩短一像素就必须留出箭头，而不能画半个图标。
        // The last sprite exactly meets the canvas edge. One pixel less must enable arrows, never a clipped icon.
        screen.init(mc, 330, 240);
        strip.show(icons.subList(0, 15));
        require(!strip.over(14, 24) && !strip.over(316, 24) && strip.iconAt(315, 24) == icons.get(14),
                "An exact fit displaced the last station");
        screen.init(mc, 329, 240);
        require(strip.over(14, 24) && strip.over(315, 24) && strip.iconAt(300, 24) == null,
                "Station clipped at the right edge instead of scrolling");
        click(screen, 315);
        require(strip.iconAt(20, 16) == icons.get(1) && strip.iconAt(295, 31) == icons.get(14),
                "One extra station did not move exactly one position");
        screen.init(mc, 330, 240);
        require(!strip.over(14, 24) && strip.iconAt(20, 16) == icons.getFirst(), "Widening kept a stale offset");

        screen.init(mc, 320, 240);
        var graph = (PlanGraphWidget) field(screen, "graph");
        var anchor = graph.items().getFirst();
        int x = graph.x(anchor), y = graph.y(anchor);
        strip.show(icons);
        require(strip.iconAt(20, 16) == icons.getFirst() && strip.iconAt(40, 16) == icons.get(1)
                        && strip.iconAt(280, 16) == icons.get(13) && strip.iconAt(300, 16) == null,
                "Overflow changed the origin, spacing or visible range");
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-start", -1, -1);
        click(screen, 14);
        click(screen, 20);
        require(screen.mouseScrolled(20, 24, 0, 1) && strip.iconAt(20, 24) == icons.getFirst(),
                "Disabled back button or icon changed the visible range");
        click(screen, 306);
        require(strip.iconAt(20, 24) == icons.get(1), "Forward arrow skipped a station");
        String tooltip = GraphSummaryScenario.capture(mc, screen, "graph-workstations-hover", 20, 24);
        require(tooltip.contains(icons.get(1).name().getString()), "Station tooltip used the old offset: " + tooltip);
        screen.mouseScrolled(20, 24, 0, -1);
        require(strip.iconAt(20, 24) == icons.get(2), "Wheel did not advance one station");
        click(screen, 14);
        require(strip.iconAt(20, 24) == icons.get(1), "Back arrow skipped a station");
        for (int i = 0; i < icons.size(); i++) screen.mouseScrolled(280, 24, 0, -1);
        click(screen, 306);
        require(strip.iconAt(20, 24) == icons.get(23) && strip.iconAt(280, 24) == icons.getLast()
                        && strip.iconAt(306, 24) == null, "Disabled next arrow wrapped or hit a hidden icon");
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-end", -1, -1);
        require(graph.x(anchor) == x && graph.y(anchor) == y, "Station input panned the underlying graph");
        strip.show(icons.subList(0, 17));
        require(strip.iconAt(20, 24) == icons.get(3), "Reduced environment left a blank tail");
        strip.show(icons.subList(0, 8));
        require(!strip.over(306, 24) && strip.iconAt(20, 24) == icons.getFirst() && !strip.over(180, 24),
                "An environment fitting in one row kept arrows or empty hit areas");
        strip.show(List.of());
        require(!strip.over(20, 24), "Missing environment left a stale hit area");
        verifyMatching(mc);
    }

    private static void click(CraftingPlanOverlay screen, int x) {
        require(screen.mouseClicked(x, 24, 0) && screen.mouseDragged(150, 90, 0, 150 - x, 66)
                        && screen.mouseReleased(150, 90, 0),
                "Station press lost ownership on the way to the canvas");
    }

    // 同样的铁锭来自两种熔炉配方和一种高炉配方，只应点亮同种工作站的可见步骤。
    // Three ingot routes share an output. Hovering the furnace should find both smelts and exclude the blast.
    private static CraftingPlanOverlay leggings(Minecraft mc) throws Exception {
        var catalog = (PlanningInput.Catalog) RecipeChoiceChecks.read(ClientBrowsePlanner.class, null, "CATALOG");
        var input = catalog.bind(true, false, Set.of(), DirectPreparationPolicy.DEFAULT, WorkstationCapability.PROCESSING_MASK, 64);
        var target = input.find(id("iron_leggings"));
        var pins = new TreeMap<String, ResourceLocation>();
        var ores = List.of(new ItemStack(Items.IRON_ORE, 2), new ItemStack(Items.RAW_IRON, 2),
                new ItemStack(Items.DEEPSLATE_IRON_ORE, 3));
        var recipes = input.producing(Ingredient.of(Items.IRON_INGOT));
        for (var slot : target.requirements()) {
            var station = pins.size() < 4 ? FURNACE : BLAST_FURNACE;
            var ore = ores.get(Math.min(2, pins.size() / 2));
            var recipe = recipes.stream().filter(r -> r.station() == station && r.requirements().getFirst().ingredient().test(ore))
                    .findFirst().orElseThrow();
            pins.put("0." + slot.slot(), recipe.id());
        }
        var request = new CraftRequest(target.id(), 1, false, false, CraftRequest.PartialPolicy.EXPLICIT_SAFE, pins);
        var view = plan(input, request, CREATED, ores.get(0), ores.get(1), ores.get(2), new ItemStack(Items.COAL, 2));
        var screen = GraphSummaryScenario.review(mc, target.id());
        GraphSummaryScenario.project(screen, view);
        screen.init(mc, mc.screen.width, mc.screen.height);
        return screen;
    }

    private static void verifyMatching(Minecraft mc) throws Exception {
        var screen = leggings(mc);
        var graph = (PlanGraphWidget) field(screen, "graph");
        var strip = screen.stationBar();
        var available = List.of(WorkstationIcon.forStation(CRAFTING_3X3), WorkstationIcon.forStation(FURNACE),
                WorkstationIcon.forStation(BLAST_FURNACE));
        strip.show(available);
        var geometry = graph.routingNodes();
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-leggings", -1, -1);
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-smelt", 40, 24);
        expectSteps(graph, FURNACE, FURNACE);
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-blast", 60, 24);
        expectSteps(graph, BLAST_FURNACE);

        // 故意复用熔炉图标，滚动后用同一坐标核对能力身份，不能按材质或旧位置反查。
        // Share a sprite on purpose. After scrolling, identity must not come from the sprite or the old offset.
        var overflow = new ArrayList<>(icons(screen.width / 20 + 5));
        overflow.set(2, new WorkstationIcon(BLAST_FURNACE, WorkstationIcon.forStation(FURNACE).stack()));
        strip.show(overflow);
        screen.mouseScrolled(40, 24, 0, -1);
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-shared-icon", 40, 24);
        expectSteps(graph, BLAST_FURNACE);
        strip.show(available);
        require(geometry == graph.routingNodes(), "Station hover changed the layout");

        var smelt = graph.items().stream().filter(c -> c.station == FURNACE && graph.isMouseOver(graph.x(c) + 8, graph.y(c) + 8))
                .findFirst().orElseThrow();
        require(graph.foldAt(graph.x(smelt) + 8, graph.y(smelt) + 8), "Cannot fold visible smelt");
        var folded = graph.routingNodes();
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-folded", 40, 24);
        expectSteps(graph, FURNACE);
        require(folded == graph.routingNodes() && !graph.highlightedNodes().contains(smelt.stepId()),
                "Hovering a station unfolded its hidden step");

        var last = mc.getLastInputType();
        try {
            mc.setLastInputType(InputType.KEYBOARD_ARROW);
            graph.setFocused(true);
            graph.keyPressed(264, 0, 0);
            GraphSummaryScenario.capture(mc, screen, "graph-workstations-focus", -1, -1);
            var focus = Set.copyOf(graph.highlightedNodes());
            var amounts = graph.visibleLabels();
            GraphSummaryScenario.capture(mc, screen, "graph-workstations-approach", 35, 47);
            GraphSummaryScenario.capture(mc, screen, "graph-workstations-override", 40, 24);
            expectSteps(graph, FURNACE);
            GraphSummaryScenario.capture(mc, screen, "graph-workstations-resume", 48, 41);
            require(!focus.isEmpty() && graph.highlightedNodes().equals(focus) && graph.visibleLabels().equals(amounts),
                    "Moving across the blank canvas to and from the station strip lost keyboard focus");
        } finally {
            graph.setFocused(false);
            mc.setLastInputType(last);
        }
    }

    private static void expectSteps(PlanGraphWidget graph, WorkstationCapability... expected) {
        var actual = graph.items().stream().filter(c -> c.hasStation() && graph.highlightedNodes().contains(c.stepId()))
                .map(c -> c.station).toList();
        require(actual.equals(List.of(expected)), "Expected " + List.of(expected) + " but lit " + actual);
    }

    // 将实际浮窗拖到可用的左箭头上。当两层都能处理输入时，只有窗口应当响应。
    // Drag the live popup over an enabled back arrow. Both layers can act, but only the popup should respond.
    static void verifyPopup(CraftingPlanOverlay screen) throws Exception {
        var strip = screen.stationBar();
        var original = new ArrayList<WorkstationIcon>();
        for (int x = 20; strip.iconAt(x, 24) != null; x += 20) original.add(strip.iconAt(x, 24));
        var popup = screen.choicePage();
        var grip = popup.gripBounds(0);
        var icons = new ArrayList<>(icons(screen.width / 20 + 5));
        // 遮住链上真实使用的工作台，否则悬停穿透到未使用的工作站时画面也可能保持不变。
        // Cover a station the pickaxe actually uses. A hover leaking to an unused station could look unchanged.
        icons.set(0, WorkstationIcon.forStation(FURNACE));
        icons.set(1, WorkstationIcon.forStation(CRAFTING_3X3));
        try {
            strip.show(icons);
            click(screen, screen.width - 14);
            require(popup.visible && strip.iconAt(20, 24) == icons.get(1), "Exposed arrow did not own its drag");
            var graph = (PlanGraphWidget) field(screen, "graph");
            GraphSummaryScenario.capture(Minecraft.getInstance(), screen, "graph-workstations-editing", -1, -1);
            var edited = Set.copyOf(graph.highlightedNodes());
            moveGrip(screen, 14, 24);
            require(popup.over(14, 24) && popup.over(20, 24), "Popup failed to cover the arrow and its neighbor");
            String tooltip = GraphSummaryScenario.capture(Minecraft.getInstance(), screen, "graph-workstations-covered", 20, 24);
            require(!edited.isEmpty() && !tooltip.contains(icons.get(1).name().getString()) && graph.highlightedNodes().equals(edited),
                    "Covered station replaced the edit focus or leaked its tooltip through the popup");
            screen.mouseScrolled(14, 24, 0, 1);
            moveGrip(screen, grip.left() + 2, grip.top() + 2);
            require(strip.iconAt(20, 24) == icons.get(1) && popup.gripBounds(0).equals(grip),
                    "Wheel or drag leaked through the popup to the covered station row");
        } finally {
            strip.show(original);
        }
    }

    private static void moveGrip(CraftingPlanOverlay screen, int x, int y) {
        var grip = screen.choicePage().gripBounds(0);
        int px = grip.left() + 2, py = grip.top() + 2;
        screen.mouseClicked(px, py, 0);
        screen.mouseDragged(x, y, 0, x - px, y - py);
        screen.mouseReleased(x, y, 0);
    }
}
