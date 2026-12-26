package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.PlanningClientFixture.field;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

/** 只重复已知图标，验证窄画布的分界，不增加注册项或改变授权快照。
 * Repeat existing icons to exercise narrow canvases without new capabilities or changes to the grant. */
final class WorkstationStripScenario {
    private static List<ItemStack> icons(int count) {
        var kinds = WorkstationIcon.ICONS;
        return IntStream.range(0, count).mapToObj(i -> kinds.get(i % kinds.size()).stack()).toList();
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
        require(strip.over(14, 24) && strip.over(315, 24) && strip.iconAt(300, 24).isEmpty(),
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
                        && strip.iconAt(280, 16) == icons.get(13) && strip.iconAt(300, 16).isEmpty(),
                "Overflow changed the origin, spacing or visible range");
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-start", -1, -1);
        click(screen, 14);
        click(screen, 20);
        require(screen.mouseScrolled(20, 24, 0, 1) && strip.iconAt(20, 24) == icons.getFirst(),
                "Disabled back button or icon changed the visible range");
        click(screen, 306);
        require(strip.iconAt(20, 24) == icons.get(1), "Forward arrow skipped a station");
        String tooltip = GraphSummaryScenario.capture(mc, screen, "graph-workstations-hover", 20, 24);
        require(tooltip.contains(icons.get(1).getHoverName().getString()), "Station tooltip used the old offset: " + tooltip);
        screen.mouseScrolled(20, 24, 0, -1);
        require(strip.iconAt(20, 24) == icons.get(2), "Wheel did not advance one station");
        click(screen, 14);
        require(strip.iconAt(20, 24) == icons.get(1), "Back arrow skipped a station");
        for (int i = 0; i < icons.size(); i++) screen.mouseScrolled(280, 24, 0, -1);
        click(screen, 306);
        require(strip.iconAt(20, 24) == icons.get(23) && strip.iconAt(280, 24) == icons.getLast()
                        && strip.iconAt(306, 24).isEmpty(), "Disabled next arrow wrapped or hit a hidden icon");
        GraphSummaryScenario.capture(mc, screen, "graph-workstations-end", -1, -1);
        require(graph.x(anchor) == x && graph.y(anchor) == y, "Station input panned the underlying graph");
        strip.show(icons.subList(0, 17));
        require(strip.iconAt(20, 24) == icons.get(3), "Reduced environment left a blank tail");
        strip.show(icons.subList(0, 8));
        require(!strip.over(306, 24) && strip.iconAt(20, 24) == icons.getFirst() && !strip.over(180, 24),
                "An environment fitting in one row kept arrows or empty hit areas");
        strip.show(List.of());
        require(!strip.over(20, 24), "Missing environment left a stale hit area");
    }

    private static void click(CraftingPlanOverlay screen, int x) {
        require(screen.mouseClicked(x, 24, 0) && screen.mouseDragged(150, 90, 0, 150 - x, 66)
                        && screen.mouseReleased(150, 90, 0),
                "Station press lost ownership on the way to the canvas");
    }

    // 将实际浮窗拖到可用的左箭头上。当两层都能处理输入时，只有窗口应当响应。
    // Drag the live popup over an enabled back arrow. Both layers can act, but only the popup should respond.
    static void verifyPopup(CraftingPlanOverlay screen) throws Exception {
        var strip = screen.stationBar();
        var original = new ArrayList<ItemStack>();
        for (int x = 20; !strip.iconAt(x, 24).isEmpty(); x += 20) original.add(strip.iconAt(x, 24));
        var popup = screen.choicePage();
        var grip = popup.gripBounds(0);
        var icons = icons(screen.width / 20 + 5);
        try {
            strip.show(icons);
            click(screen, screen.width - 14);
            require(popup.visible && strip.iconAt(20, 24) == icons.get(1), "Exposed arrow did not own its drag");
            moveGrip(screen, 14, 24);
            require(popup.over(14, 24) && popup.over(20, 24), "Popup failed to cover the arrow and its neighbor");
            String tooltip = GraphSummaryScenario.capture(Minecraft.getInstance(), screen, "graph-workstations-covered", 20, 24);
            require(!tooltip.contains(icons.get(1).getHoverName().getString()), "Covered station tooltip leaked through the popup");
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
